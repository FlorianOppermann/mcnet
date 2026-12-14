package de.oppermann.mcnet.backup;

import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * Backups ganzer Server-Ordner als .tar.gz unter &lt;Server-Verzeichnis&gt;/.backups/&lt;server&gt;/ –
 * standardmäßig auf dem Knoten, auf dem der Server liegt, wahlweise gesammelt auf einem Backup-Knoten.
 * Laufende Server werden im Betrieb gesichert (save-off / save-all flush / save-on). Gepackt wird mit
 * tar in einem kurzlebigen Container auf dem jeweiligen Knoten (schnell, kein Umweg über den Proxy).
 */
public final class BackupService {

  static final String DIR = ".backups";
  public static final int KEEP = 3;
  static final Pattern FILE = Pattern.compile("(\\d{8}-\\d{6})-(auto|manual|restore)\\.tar\\.gz");
  private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
  private static final Pattern DAILY = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");
  private static final Pattern EVERY = Pattern.compile("([1-9]|1\\d|2[0-4])h");

  /** Ein Backup: Datei, Knoten, Größe, Zeitpunkt (ms), Art (auto, manual, restore). */
  public record Entry(String server, String file, String node, long size, long time, String kind) {
    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("file", file);
      m.put("node", node);
      m.put("size", size);
      m.put("time", time);
      m.put("kind", kind);
      return m;
    }
  }

  /** Für Tests ersetzbar: Befehl auf einem Knoten in einem Wegwerf-Container ausführen. */
  public interface JobRunner {
    String run(NodeRegistry.Node node, String script, String... args) throws IOException;
  }

  private final ServerManager mgr;
  private final NetworkState st;
  private final Logger log;
  private final ZoneId zone;
  private final AtomicBoolean scheduledRun = new AtomicBoolean();
  public volatile JobRunner jobs = BackupService::runJob;
  public volatile String lastRunSummary;

  public BackupService(ServerManager mgr, NetworkState st, Logger log, String timezone) {
    this.mgr = mgr;
    this.st = st;
    this.log = log;
    this.zone = ZoneId.of(timezone);
  }

  // ---------------------------------------------------------------- Einstellungen

  /** "aus", "HH:mm" (täglich) oder "6h" (alle 6 Stunden). */
  public static String parseSchedule(String v) {
    String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    if (s.isEmpty() || s.equals("off") || s.equals("aus")) {
      return null;
    }
    if (s.matches("\\d:[0-5]\\d")) {
      s = "0" + s;
    }
    if (s.matches("\\d{1,2}")) {
      s = s + "h";
    }
    if (DAILY.matcher(s).matches() || EVERY.matcher(s).matches()) {
      return s;
    }
    throw new UserException("Zeitplan: off, eine Uhrzeit (z. B. 04:30) oder ein Abstand (z. B. 6h, 1–24h).");
  }

  /** "850 MB" bzw. "2,3 GB". */
  public static String size(long bytes) {
    long mb = Math.max(1, bytes / 1048576);
    return mb < 1024 ? mb + " MB" : String.format(Locale.GERMANY, "%.1f GB", mb / 1024.0);
  }

  public static String describeSchedule(String s) {
    if (s == null) {
      return "aus";
    }
    return s.endsWith("h") ? "alle " + s.substring(0, s.length() - 1) + " Stunden" : "täglich um " + s;
  }

  public void setSchedule(String value) {
    String s = parseSchedule(value);
    st.setBackupSchedule(s);
    if (s != null) {
      // beim Einschalten bekommt jeder Server einmal ein Backup
      for (ManagedServer m : mgr.all()) {
        if (!st.backupExcluded(m.name)) {
          st.setBackupDirty(m.name, true);
        }
      }
    }
  }

  public void setNode(String name) {
    if (name == null || name.isBlank() || name.equalsIgnoreCase("default") || name.equalsIgnoreCase("standard")) {
      st.setBackupNode(null);
      return;
    }
    NodeRegistry.Node n = mgr.nodes().get(name);
    if (n == null) {
      throw new UserException("Knoten '" + name + "' gibt es nicht. Vorhanden: "
          + String.join(", ", mgr.nodes().all().stream().map(x -> x.name).sorted().toList()));
    }
    st.setBackupNode(n.name);
  }

  /** Backup-Knoten oder null (= jeweils der Knoten des Servers). */
  NodeRegistry.Node backupNode() {
    String n = st.backupNode();
    return n == null ? null : mgr.nodes().get(n);
  }

  // ---------------------------------------------------------------- Sichern

  /** Backup jetzt anlegen (manuell). Laufende Server werden im Betrieb gesichert. */
  public CompletableFuture<Entry> create(String name, String kind, Consumer<String> progress) {
    ManagedServer s = mgr.require(name);
    return mgr.busyCall(s.name, () -> doCreate(s, kind, progress));
  }

  Entry doCreate(ManagedServer s, String kind, Consumer<String> progress) throws IOException {
    return doCreate(s, kind, progress, null);
  }

  /** keepFile: dieses Backup beim Aufräumen nie löschen (das gerade eingespielte). */
  private Entry doCreate(ManagedServer s, String kind, Consumer<String> progress, String keepFile)
      throws IOException {
    NodeRegistry.Node node = mgr.nodeOf(s);
    mgr.filesOf(s); // weckt einen schlafenden Proxmox-Knoten
    String file = ZonedDateTime.now(zone).format(TS) + "-" + kind + ".tar.gz";
    boolean hot = s.running;
    progress.accept("Sichere " + s.name + (hot ? " im laufenden Betrieb" : "") + " …");
    if (hot) {
      try {
        mgr.access().rcon(s, List.of("save-off", "save-all flush"));
      } catch (IOException e) {
        throw new UserException(s.name + " antwortet nicht (RCON) – Backup abgebrochen.");
      }
    }
    long size;
    try {
      String out = jobs.run(node, "set -e; mkdir -p \"/servers/" + DIR + "/$1\"; cd /servers; "
          + "tar -czf \"" + DIR + "/$1/$2.part\" --exclude=\"$1/logs\" --exclude=\"$1/crash-reports\" "
          + "--exclude=\"$1/world.old-*\" \"$1\"; "
          + "mv \"" + DIR + "/$1/$2.part\" \"" + DIR + "/$1/$2\"; "
          + "wc -c < \"" + DIR + "/$1/$2\"", s.name, file);
      size = parseSize(out);
    } finally {
      if (hot) {
        try {
          mgr.access().rcon(s, List.of("save-on"));
        } catch (IOException e) {
          log.warn(s.name + ": save-on nach dem Backup fehlgeschlagen: " + e.getMessage());
        }
      }
    }
    Entry e = new Entry(s.name, file, node.name, size, System.currentTimeMillis(), kind);
    NodeRegistry.Node target = backupNode();
    if (target != null && !target.name.equals(node.name)) {
      progress.accept("Übertrage das Backup auf " + target.name + " …");
      copy(node, target, s.name, file);
      node.files.delete(DIR + "/" + s.name + "/" + file);
      e = new Entry(s.name, file, target.name, size, e.time(), kind);
      prune(target, s.name, keepFile);
    } else {
      prune(node, s.name, keepFile);
    }
    if (!s.running) {
      st.setBackupDirty(s.name, false);
    }
    log.info("Backup " + s.name + "/" + file + " (" + size(size) + ") auf " + e.node());
    return e;
  }

  static long parseSize(String out) {
    String[] lines = out == null ? new String[0] : out.strip().split("\\s+");
    try {
      return lines.length == 0 ? 0 : Long.parseLong(lines[lines.length - 1]);
    } catch (NumberFormatException ex) {
      return 0;
    }
  }

  /** Nur die letzten KEEP Backups behalten (Sicherheitskopien vor dem Wiederherstellen: nur die neueste). */
  void prune(NodeRegistry.Node node, String server, String keepFile) throws IOException {
    List<Entry> all = listOn(node, server);
    int regular = 0;
    int safety = 0;
    for (Entry e : all) {
      boolean keep;
      if (e.kind().equals("restore")) {
        keep = ++safety <= 1;
      } else {
        keep = ++regular <= KEEP;
      }
      if (!keep && !e.file().equals(keepFile)) {
        node.files.delete(DIR + "/" + server + "/" + e.file());
        log.info("Altes Backup entfernt: " + server + "/" + e.file());
      }
    }
  }

  /** Kopiert ein Backup von einem Knoten auf einen anderen (über einen Zwischenordner hier). */
  private void copy(NodeRegistry.Node from, NodeRegistry.Node to, String server, String file) throws IOException {
    Path tmp = Files.createTempDirectory("mcnet-backup-");
    try {
      from.files.pull(DIR + "/" + server, tmp, rel -> rel.equals(file));
      if (!Files.exists(tmp.resolve(file))) {
        throw new UserException("Backup " + file + " ließ sich nicht von " + from.name + " holen.");
      }
      to.files.push(tmp, DIR + "/" + server);
    } finally {
      ServerManager.deleteRecursively(tmp);
    }
  }

  // ---------------------------------------------------------------- Auflisten

  List<Entry> listOn(NodeRegistry.Node node, String server) throws IOException {
    List<Entry> out = new ArrayList<>();
    for (ServerFiles.FileInfo f : node.files.list(DIR + "/" + server)) {
      Matcher m = FILE.matcher(f.name());
      if (f.dir() || !m.matches()) {
        continue;
      }
      long time;
      try {
        time = java.time.LocalDateTime.parse(m.group(1), TS).atZone(zone).toInstant().toEpochMilli();
      } catch (RuntimeException ex) {
        time = f.mtime();
      }
      out.add(new Entry(server, f.name(), node.name, f.size(), time, m.group(2)));
    }
    out.sort(Comparator.comparing(Entry::file).reversed());
    return out;
  }

  /** Alle Backups eines Servers – vom Knoten des Servers und vom Backup-Knoten, neueste zuerst. */
  public List<Entry> list(String name) throws IOException {
    ManagedServer s = mgr.require(name);
    List<Entry> out = new ArrayList<>();
    NodeRegistry.Node own = mgr.nodeOf(s);
    if (own.local() || own.online) {
      out.addAll(listOn(own, s.name));
    }
    NodeRegistry.Node b = backupNode();
    if (b != null && !b.name.equals(own.name) && (b.local() || b.online)) {
      out.addAll(listOn(b, s.name));
    }
    out.sort(Comparator.comparing(Entry::file).reversed());
    return out;
  }

  // ---------------------------------------------------------------- Wiederherstellen

  /**
   * Spielt ein Backup ein. Läuft der Server, wird er vorher gestoppt; der aktuelle Stand wird
   * vorher als Sicherheitskopie ("restore") gesichert.
   */
  public CompletableFuture<Entry> restore(String name, String file, Consumer<String> progress) {
    ManagedServer s = mgr.require(name);
    if (file == null || !FILE.matcher(file).matches()) {
      throw new UserException("Unbekanntes Backup: " + file);
    }
    CompletableFuture<Void> stopped = s.running
        ? mgr.lifecycle().stop(s.name, "Backup wird eingespielt") : CompletableFuture.completedFuture(null);
    return stopped.thenCompose(v -> mgr.busyCall(s.name, () -> doRestore(s, file, progress)));
  }

  private Entry doRestore(ManagedServer s, String file, Consumer<String> progress) throws IOException {
    Entry src = list(s.name).stream().filter(e -> e.file().equals(file)).findFirst()
        .orElseThrow(() -> new UserException("Backup " + file + " von " + s.name + " gibt es nicht (mehr)."));
    NodeRegistry.Node node = mgr.nodeOf(s);
    progress.accept("Sichere den aktuellen Stand vorher …");
    doCreate(s, "restore", progress, file);
    boolean copied = false;
    if (!src.node().equals(node.name)) {
      NodeRegistry.Node from = mgr.nodes().get(src.node());
      if (from == null) {
        throw new UserException("Knoten " + src.node() + " ist nicht mehr eingerichtet.");
      }
      progress.accept("Hole das Backup von " + from.name + " …");
      copy(from, node, s.name, file);
      copied = true;
    }
    progress.accept("Spiele " + file + " ein …");
    try {
      jobs.run(node, "set -e; cd /servers; rm -rf \"$1.restoring\"; mkdir \"$1.restoring\"; "
          + "tar -xzf \"" + DIR + "/$1/$2\" -C \"$1.restoring\"; [ -d \"$1.restoring/$1\" ]; "
          + "rm -rf \"$1\"; mv \"$1.restoring/$1\" \"$1\"; rm -rf \"$1.restoring\"; "
          + "chown -R 1000:1000 \"$1\"", s.name, file);
    } finally {
      if (copied) {
        node.files.delete(DIR + "/" + s.name + "/" + file);
      }
    }
    log.info(s.name + ": Backup " + file + " eingespielt");
    return src;
  }

  // ---------------------------------------------------------------- Zeitplan

  /** Alle 30 s aus dem Idle-Tick: geänderte Server merken, fällige Läufe starten. */
  public void tick() {
    for (ManagedServer s : mgr.all()) {
      if (s.running && !st.backupExcluded(s.name)) {
        st.setBackupDirty(s.name, true);
      }
    }
    String sch = st.backupSchedule();
    if (sch == null || !due(sch, st.backupLastRun(), ZonedDateTime.now(zone))) {
      return;
    }
    if (!scheduledRun.compareAndSet(false, true)) {
      return;
    }
    st.setBackupLastRun(System.currentTimeMillis());
    Thread t = new Thread(this::runScheduled, "mcnet-backups");
    t.setDaemon(true);
    t.start();
  }

  public static boolean due(String schedule, long lastRun, ZonedDateTime now) {
    if (schedule.endsWith("h")) {
      long hours = Long.parseLong(schedule.substring(0, schedule.length() - 1));
      return now.toInstant().toEpochMilli() - lastRun >= hours * 3600_000L - 60_000L;
    }
    ZonedDateTime at = now.with(LocalTime.parse(schedule)).withSecond(0).withNano(0);
    if (at.isAfter(now)) {
      at = at.minusDays(1); // letzter fälliger Zeitpunkt
    }
    return lastRun < at.toInstant().toEpochMilli() && now.toInstant().toEpochMilli() - at.toInstant().toEpochMilli() < 3 * 3600_000L;
  }

  /** Sichert alle Server, die seit ihrem letzten Backup liefen (nacheinander). */
  void runScheduled() {
    try {
      List<String> ok = new ArrayList<>();
      List<String> failed = new ArrayList<>();
      long bytes = 0;
      for (String name : st.backupDirty()) {
        if (mgr.get(name) == null || st.backupExcluded(name)) {
          st.setBackupDirty(name, false);
          continue;
        }
        try {
          Entry e = create(name, "auto", m -> { }).get(6, java.util.concurrent.TimeUnit.HOURS);
          bytes += e.size();
          ok.add(name);
          if (mgr.get(name) != null && !mgr.get(name).running) {
            st.setBackupDirty(name, false);
          }
        } catch (Exception e) {
          failed.add(name + " (" + Msg.describe(e) + ")");
          log.warn("Automatisches Backup von " + name + " fehlgeschlagen: " + Msg.describe(e));
        }
      }
      if (ok.isEmpty() && failed.isEmpty()) {
        lastRunSummary = "nichts zu sichern";
        return;
      }
      lastRunSummary = ok.size() + " gesichert" + (failed.isEmpty() ? "" : ", " + failed.size() + " fehlgeschlagen");
      mgr.event((failed.isEmpty() ? "💾 Automatisches Backup: " : "⚠️ Automatisches Backup: ")
          + (ok.isEmpty() ? "" : String.join(", ", ok) + " (" + size(bytes) + ")")
          + (failed.isEmpty() ? "" : (ok.isEmpty() ? "" : " – ") + "fehlgeschlagen: " + String.join(", ", failed)));
    } finally {
      scheduledRun.set(false);
    }
  }

  public boolean scheduledRunning() {
    return scheduledRun.get();
  }

  /** Startet den automatischen Lauf sofort (alle geänderten Server). */
  public boolean runNow() {
    if (!scheduledRun.compareAndSet(false, true)) {
      return false;
    }
    for (ManagedServer m : mgr.all()) {
      if (!st.backupExcluded(m.name)) {
        st.setBackupDirty(m.name, true);
      }
    }
    Thread t = new Thread(this::runScheduled, "mcnet-backups");
    t.setDaemon(true);
    t.start();
    return true;
  }

  public Map<String, Object> status() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("schedule", st.backupSchedule());
    m.put("scheduleText", describeSchedule(st.backupSchedule()));
    m.put("node", st.backupNode());
    m.put("nodes", mgr.nodes().all().stream().map(n -> n.name).sorted().toList());
    m.put("lastRun", st.backupLastRun());
    m.put("lastRunSummary", lastRunSummary);
    m.put("running", scheduledRun.get());
    m.put("excluded", new ArrayList<>(st.backupExcludedAll()));
    m.put("keep", KEEP);
    m.put("restart", st.restartTime());
    return m;
  }

  // ---------------------------------------------------------------- Ausführung auf dem Knoten

  private static String runJob(NodeRegistry.Node node, String script, String... args) throws IOException {
    List<String> cmd = new ArrayList<>(List.of("sh", "-c", script, "sh"));
    cmd.addAll(List.of(args));
    DockerClient.JobResult r = node.docker.runJob(ServerFiles.Remote.JOB_IMAGE, cmd,
        List.of(node.hostDir + ":/servers"), 6 * 3600);
    if (r.exitCode() != 0) {
      throw new IOException("auf " + node.name + " fehlgeschlagen (" + r.exitCode() + "): " + r.output().strip());
    }
    return r.output();
  }
}
