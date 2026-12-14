package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.UpdateChecker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * Leistungsüberwachung: misst jede Minute TPS, Tick-Zeit, CPU, RAM, Spieler, Chunks und Entities pro
 * Server sowie CPU/RAM/Platte pro Knoten. Hebt 24 h minutengenau und 7 Tage in 10-Minuten-Mitteln auf.
 * Warnungen (Lag, Absturz/hängt, RAM, Platte) erscheinen im Dashboard und – pro Art einstellbar – in Discord.
 *
 * <p>Gemessen wird mit Bordmitteln über RCON: {@code tick query} (ab 1.20.3), {@code tps}/{@code mspt}
 * (Paper), {@code neoforge tps}/{@code forge tps}, {@code list}, {@code execute if entity @e} und
 * {@code paper chunkinfo}.
 */
public final class PerformanceMonitor {
  private final MonitorViews views = new MonitorViews(this);

  final AlertCenter alerts = new AlertCenter(this);


  /** Spalten einer Server-Zeile (Spalte 0 ist die Zeit in Sekunden). */
  public static final List<String> SERVER_FIELDS = List.of("tps", "mspt", "p95", "cpu", "mem", "memMax", "players",
      "chunks", "entities");
  /** Spalten einer Knoten-Zeile: CPU in % aller Kerne, RAM belegt/gesamt (MB), Platte in %. */
  public static final List<String> HOST_FIELDS = List.of("cpu", "mem", "memMax", "disk");

  static final long FINE_KEEP = 24 * 3600;
  static final long COARSE_STEP = 600;
  static final long COARSE_KEEP = 7 * 24 * 3600;

  // ================================================================ Zeitreihe

  // ================================================================ Auslesen

  static final Pattern LIST = Pattern.compile("There are (\\d+)");
  static final Pattern TICK_RATE = Pattern.compile("Target tick rate: ([0-9]+(?:[.,][0-9]+)?)");
  static final Pattern TICK_AVG = Pattern.compile("Average time per tick: ([0-9]+(?:[.,][0-9]+)?) ?ms");
  static final Pattern TICK_PCT = Pattern.compile(
      "P50: ([0-9]+(?:[.,][0-9]+)?) ?ms,? P95: ([0-9]+(?:[.,][0-9]+)?) ?ms");
  static final Pattern MSPT = Pattern.compile(
      "([0-9]+(?:\\.[0-9]+)?)/([0-9]+(?:\\.[0-9]+)?)/([0-9]+(?:\\.[0-9]+)?)");
  static final Pattern COUNT = Pattern.compile("count: (\\d+)");
  static final Pattern CHUNKS = Pattern.compile("Total: ?(\\d+)");

  // ================================================================ Zustand

  /** RCON-Zugriff (für Tests austauschbar). */
  public interface RconAccess {
    List<String> run(ManagedServer s, List<String> commands) throws IOException;
  }

  /** Knoten messen → {CPU %, RAM belegt MB, RAM gesamt MB, Platte %} oder null (diesmal nicht). */
  public interface HostProbe {
    double[] probe(NodeRegistry.Node n, long minute) throws IOException;
  }

  /** Laufzeit-Zustand pro Server. */
  private static final class Live {
    int lowTps;
    int highRam;
    int rconFails;
    boolean rconSeen;
    final Set<String> unsupported = ConcurrentHashMap.newKeySet();
  }

  private static final class HostLive {
    int highRam;
    long[] cpu;
  }

  final ServerManager mgr;
  final Path dir;
  final Logger log;
  public final MonitorConfig config = new MonitorConfig();
  final Map<String, MetricSeries> series = new ConcurrentHashMap<>();
  private final Map<String, Live> live = new ConcurrentHashMap<>();
  private final Map<String, HostLive> hosts = new ConcurrentHashMap<>();
  private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  volatile BiConsumer<String, String> discord = (a, b) -> { };
  private volatile RconAccess rcon;
  private volatile HostProbe hostProbe;
  private volatile LongSupplier clock = () -> System.currentTimeMillis() / 1000;
  private int ticks;

  /** Einmal pro Minute: alle laufenden Server und erreichbaren Knoten messen (blockiert bis fertig). */
  private final java.util.concurrent.atomic.AtomicBoolean ticking = new java.util.concurrent.atomic.AtomicBoolean();

  public PerformanceMonitor(ServerManager mgr, Path dir, Logger log) {
    this.mgr = mgr;
    this.dir = dir;
    this.log = log;
    this.rcon = mgr.access()::rcon;
    this.hostProbe = this::probeHost;
    load();
  }

  public void setDiscord(BiConsumer<String, String> d) {
    this.discord = d == null ? (a, b) -> { } : d;
  }

  public void setRcon(RconAccess r) {
    this.rcon = r;
  }

  public void setHostProbe(HostProbe p) {
    this.hostProbe = p;
  }

  public void setClock(LongSupplier secondsClock) {
    this.clock = secondsClock;
  }

  long now() {
    return clock.getAsLong();
  }

  // ---------------------------------------------------------------- Laden/Speichern

  private void load() {
    if (dir == null) {
      return;
    }
    try {
      Files.createDirectories(dir);
      Path a = dir.resolve("alerts.json");
      if (Files.exists(a)) {
        Map<String, Object> m = Json.obj(Json.parse(Files.readString(a, StandardCharsets.UTF_8)));
        config.apply(Json.obj(m.get("config")));
        for (Object o : Json.arr(m.get("history"))) {
          Map<String, Object> h = Json.obj(o);
          AlertKind k = AlertKind.of(Json.str(h, "kind"));
          if (k != null) {
            alerts.history.addLast(new Alert(k, Json.str(h, "subject"), Json.str(h, "text"), lng(h.get("since")),
                Math.max(1, lng(h.get("ended")))));
          }
        }
      }
      try (var files = Files.list(dir)) {
        for (Path p : files.toList()) {
          String f = p.getFileName().toString();
          if (!f.endsWith(".json") || f.equals("alerts.json")) {
            continue;
          }
          String key = f.substring(0, f.length() - 5);
          MetricSeries s = new MetricSeries(key.startsWith("node-") ? HOST_FIELDS.size() : SERVER_FIELDS.size());
          try {
            s.load(Files.readString(p, StandardCharsets.UTF_8), now());
            series.put(key, s);
          } catch (RuntimeException e) {
            log.warn("Leistungsdaten " + f + " nicht lesbar – verworfen: " + e.getMessage());
          }
        }
      }
    } catch (IOException | RuntimeException e) {
      log.warn("Leistungsdaten nicht lesbar: " + e.getMessage());
    }
  }

  private static long lng(Object o) {
    return o instanceof Number n ? n.longValue() : 0;
  }

  /** Speichert geänderte Zeitreihen und die Einstellungen. */
  public synchronized void save() {
    if (dir == null) {
      return;
    }
    try {
      Files.createDirectories(dir);
      for (Map.Entry<String, MetricSeries> e : series.entrySet()) {
        if (e.getValue().dirty) {
          e.getValue().dirty = false;
          write(dir.resolve(e.getKey() + ".json"), e.getValue().toJson());
        }
      }
      alerts.saveAlerts();
    } catch (IOException e) {
      log.warn("Leistungsdaten speichern fehlgeschlagen: " + e.getMessage());
    }
  }

  static void write(Path p, String text) throws IOException {
    Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
    Files.writeString(tmp, text, StandardCharsets.UTF_8);
    Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  public void stop() {
    save();
    pool.shutdownNow();
  }

  // ---------------------------------------------------------------- Messen

  public static String serverKey(String name) {
    return "server-" + name;
  }

  public static String nodeKey(String name) {
    return "node-" + name;
  }

  public MetricSeries series(String key) {
    return series.get(key);
  }

  public MetricSeries seriesFor(String key, int fields) {
    return series.computeIfAbsent(key, k -> new MetricSeries(fields));
  }

  public void tick() {
    if (!ticking.compareAndSet(false, true)) {
      return; // letzte Messung läuft noch
    }
    try {
      tick0();
    } finally {
      ticking.set(false);
    }
  }

  private void tick0() {
    long t = now();
    List<Callable<Void>> jobs = new ArrayList<>();
    for (ManagedServer s : mgr.all()) {
      Live l = live.computeIfAbsent(s.name, k -> new Live());
      if (!s.running || !mgr.access().nodeAwake(s)) {
        stopped(s, l);
        continue;
      }
      if (mgr.isPending(s.name) || mgr.isBusy(s.name)) {
        l.rconFails = 0; // startet gerade / wird umgebaut
        continue;
      }
      jobs.add(() -> {
        sample(s, l, t);
        return null;
      });
    }
    for (NodeRegistry.Node n : mgr.nodes().all()) {
      if (!n.local() && (!n.online || n.poweredOff)) {
        continue;
      }
      jobs.add(() -> {
        sampleHost(n, t);
        return null;
      });
    }
    try {
      pool.invokeAll(jobs, 50, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (java.util.concurrent.RejectedExecutionException e) {
      return; // wird gerade beendet
    }
    if (++ticks % 10 == 0) {
      save();
      cleanup();
    }
  }

  private void stopped(ManagedServer s, Live l) {
    s.tps = null;
    l.lowTps = 0;
    l.highRam = 0;
    l.rconFails = 0;
    l.rconSeen = false;
    l.unsupported.clear();
    // Server ist aus: laufende Warnungen für ihn sind erledigt (ohne Entwarnung in Discord)
    for (AlertKind k : List.of(AlertKind.LAG, AlertKind.RAM, AlertKind.CRASH)) {
      alerts.resolve(k, s.name, null);
    }
  }

  /** Befehle für eine Messung; nicht unterstützte werden bis zum nächsten Start weggelassen. */
  public static List<String> plan(ManagedServer s, Set<String> unsupported) {
    List<String> cmds = new ArrayList<>();
    cmds.add("list");
    cmds.add("tick query");
    String tps = UpdateChecker.tpsCommand(s);
    if (tps != null) {
      cmds.add(tps);
    }
    if (s.paperLike()) {
      cmds.add("mspt");
      cmds.add("paper chunkinfo *");
    }
    cmds.add("execute if entity @e");
    cmds.removeIf(unsupported::contains);
    if (!cmds.contains("list")) {
      cmds.add(0, "list");
    }
    return cmds;
  }

  void sample(ManagedServer s, Live l, long t) {
    double[] row = new double[SERVER_FIELDS.size() + 1];
    java.util.Arrays.fill(row, Double.NaN);
    row[0] = t;
    DockerClient.Usage u = s.usage;
    if (u != null) {
      row[4] = u.cpuPercent();
      row[5] = u.memMb();
      row[6] = u.limitMb();
    }
    if (s.mcVersion == null) {
      mgr.lifecycle().refreshVersion(s); // echte Version für "LATEST"-Server nachholen
    }
    List<String> cmds = plan(s, l.unsupported);
    List<String> out = null;
    try {
      out = rcon.run(s, cmds);
    } catch (IOException | RuntimeException e) {
      if (l.rconSeen) {
        l.rconFails++;
        if (l.rconFails >= config.hangMinutes) {
          alerts.raise(AlertKind.CRASH, s.name, I18n.shared(() -> I18n.tr("performancemonitor.reagiert_nicht_mehr_seit_min", "name", s.name, "rconFails", l.rconFails)), null);
        }
      }
    }
    Double tps = null;
    if (out != null) {
      l.rconFails = 0;
      l.rconSeen = true;
      alerts.resolve(AlertKind.CRASH, s.name, I18n.tr("performancemonitor.reagiert_wieder", "name", s.name));
      double[] tq = null;
      double[] mspt = null;
      for (int i = 0; i < cmds.size() && i < out.size(); i++) {
        String c = cmds.get(i);
        String o = out.get(i);
        if (MetricParsers.unknown(o)) {
          if (!c.equals("list")) {
            l.unsupported.add(c);
          }
          continue;
        }
        switch (c) {
          case "list" -> {
            row[7] = MetricParsers.players(o);
            if (s.direct() && !Double.isNaN(row[7])) {
              s.directPlayers = (int) row[7];
            }
          }
          case "tick query" -> tq = MetricParsers.tickQuery(o);
          case "mspt" -> mspt = MetricParsers.paperMspt(o);
          case "paper chunkinfo *" -> row[8] = MetricParsers.chunks(o);
          case "execute if entity @e" -> row[9] = MetricParsers.count(o);
          default -> {
            Double v = UpdateChecker.parseTps(o);
            if (v != null) {
              tps = v;
            }
          }
        }
      }
      if (tq != null) {
        row[2] = tq[1];
        row[3] = tq[3];
        if (tps == null && !Double.isNaN(tq[1]) && tq[1] > 0) {
          double target = Double.isNaN(tq[0]) ? 20 : tq[0];
          tps = Math.min(target, 1000.0 / tq[1]);
        }
      } else if (mspt != null) {
        row[2] = mspt[0];
      }
      if (tps != null) {
        row[1] = Math.min(20, tps);
      }
    }
    s.tps = tps;
    seriesFor(serverKey(s.name), SERVER_FIELDS.size()).add(row);
    checkLag(s.name, l, row[1], row[2]);
    checkRam(s.name, l, row[5], row[6]);
  }

  private void checkLag(String name, Live l, double tps, double mspt) {
    if (Double.isNaN(tps)) {
      return;
    }
    String t = MonitorViews.fmt(tps);
    if (tps < config.lagTps) {
      l.lowTps++;
      if (l.lowTps >= config.lagMinutes) {
        alerts.raise(AlertKind.LAG, name, I18n.shared(() -> I18n.tr("performancemonitor.laggt_tps_seit_min_unter", "name", name, "t", t, "value", (Double.isNaN(mspt) ? "" : I18n.tr("performancemonitor.ms_pro_tick", "round", Math.round(mspt))), "lowTps", l.lowTps, "fmt", MonitorViews.fmt(config.lagTps))), null);
      }
    } else {
      l.lowTps = 0;
      if (tps >= Math.min(19.5, config.lagTps + 3)) {
        alerts.resolve(AlertKind.LAG, name, I18n.tr("performancemonitor.laeuft_wieder_fluessig_tps", "name", name, "t", t));
      }
    }
  }

  private void checkRam(String name, Live l, double mem, double max) {
    if (Double.isNaN(mem) || Double.isNaN(max) || max <= 0) {
      return;
    }
    double pct = 100 * mem / max;
    if (pct >= config.ramPercent) {
      l.highRam++;
      if (l.highRam >= 3) {
        alerts.raise(AlertKind.RAM, name, I18n.shared(() -> I18n.tr("performancemonitor.braucht_fast_den_ganzen_ram", "name", name, "gb", MonitorViews.gb(mem), "gb2", MonitorViews.gb(max), "round", Math.round(pct))), null);
      }
    } else {
      l.highRam = 0;
      if (pct < config.ramPercent - 5) {
        alerts.resolve(AlertKind.RAM, name, I18n.tr("performancemonitor.ram_von_wieder_im_gruenen", "name", name, "round", Math.round(pct)));
      }
    }
  }

  static String label(NodeRegistry.Node n) {
    return n.local() ? "Hetzner" : n.name;
  }

  void sampleHost(NodeRegistry.Node n, long t) {
    double[] v;
    try {
      v = hostProbe.probe(n, t / 60);
    } catch (IOException | RuntimeException e) {
      log.debug("Knoten " + n.name + " messen: " + e.getMessage());
      return;
    }
    if (v == null) {
      return;
    }
    double[] row = new double[HOST_FIELDS.size() + 1];
    row[0] = t;
    System.arraycopy(v, 0, row, 1, Math.min(v.length, HOST_FIELDS.size()));
    seriesFor(nodeKey(n.name), HOST_FIELDS.size()).add(row);
    HostLive h = hosts.computeIfAbsent(n.name, k -> new HostLive());
    String subject = "host:" + n.name;
    String lbl = label(n);
    if (!Double.isNaN(row[2]) && !Double.isNaN(row[3]) && row[3] > 0) {
      double pct = 100 * row[2] / row[3];
      if (pct >= config.hostRamPercent) {
        if (++h.highRam >= 3) {
          alerts.raise(AlertKind.RAM, subject, I18n.shared(() -> I18n.tr("performancemonitor.knoten_hat_kaum_noch_freien", "lbl", lbl, "gb", MonitorViews.gb(row[2]), "gb2", MonitorViews.gb(row[3]))), null);
        }
      } else {
        h.highRam = 0;
        if (pct < config.hostRamPercent - 5) {
          alerts.resolve(AlertKind.RAM, subject, I18n.tr("performancemonitor.ram_auf_wieder_entspannt", "lbl", lbl, "round", Math.round(pct)));
        }
      }
    }
    if (!Double.isNaN(row[4])) {
      if (row[4] >= config.diskPercent) {
        alerts.raise(AlertKind.DISK, subject, I18n.shared(() -> I18n.tr("performancemonitor.platte_auf_ist_zu_voll", "lbl", lbl, "round", Math.round(row[4]))), null);
      } else if (row[4] < config.diskPercent - 3) {
        alerts.resolve(AlertKind.DISK, subject, I18n.tr("performancemonitor.platte_auf_wieder_bei", "lbl", lbl, "round", Math.round(row[4])));
      }
    }
  }

  /** Standard-Messung eines Knotens. */
  private double[] probeHost(NodeRegistry.Node n, long minute) throws IOException {
    if (n.local()) {
      HostLive h = hosts.computeIfAbsent(n.name, k -> new HostLive());
      long[] now = null;
      try {
        now = MetricParsers.cpuTicks(Files.readAllLines(Path.of("/proc/stat")).get(0));
      } catch (IOException | RuntimeException e) {
        // kein /proc – CPU bleibt leer
      }
      double cpu = MetricParsers.cpuPercent(h.cpu, now);
      h.cpu = now;
      HostStats.Mem m = HostStats.memory();
      double disk = Double.NaN;
      try {
        int d = n.files.diskPercent();
        disk = d < 0 ? Double.NaN : d;
      } catch (IOException | RuntimeException e) {
        // egal
      }
      return new double[] {cpu, m == null ? Double.NaN : m.totalMb() - m.availableMb(),
          m == null ? Double.NaN : m.totalMb(), disk};
    }
    double disk = n.diskPercent < 0 ? Double.NaN : n.diskPercent;
    ProxmoxClient px = n.proxmox;
    if (px != null) {
      double[] u = px.usage();
      return new double[] {u[0], u[1], u[2], Double.isNaN(disk) ? u[3] : disk};
    }
    if (minute % 5 != 0) {
      return null; // ohne Proxmox nur alle 5 Minuten (kurzer Hilfscontainer)
    }
    DockerClient.JobResult r = n.docker.runJob(ServerFiles.Remote.JOB_IMAGE, List.of("sh", "-c",
        "head -1 /proc/stat; grep -E '^(MemTotal|MemAvailable):' /proc/meminfo; sleep 1; head -1 /proc/stat"),
        List.of(), 60);
    double[] v = MetricParsers.parseHostJob(r.output());
    return new double[] {v[0], v[1], v[2], disk};
  }

  /** Alle 10 Minuten: Daten gelöschter Server und Knoten wegwerfen. */
  public void cleanup() {
    for (String key : new ArrayList<>(series.keySet())) {
      boolean keep = key.startsWith("server-") ? mgr.get(key.substring(7)) != null
          : !key.startsWith("node-") || mgr.nodes().get(key.substring(5)) != null;
      if (!keep) {
        series.remove(key);
        live.remove(key.substring(key.indexOf('-') + 1));
        if (dir != null) {
          try {
            Files.deleteIfExists(dir.resolve(key + ".json"));
          } catch (IOException e) {
            // egal
          }
        }
      }
    }
  }

  // ---------------------------------------------------------------- Warnungen

  /** Einstellungen ändern; liefert eine kurze Beschreibung fürs Protokoll. */
  public String setConfig(Map<String, Object> m) {
    config.apply(m);
    try {
      alerts.saveAlerts();
    } catch (IOException e) {
      log.warn("alerts.json speichern: " + e.getMessage());
    }
    StringBuilder b = new StringBuilder("Discord:");
    for (AlertKind k : AlertKind.values()) {
      b.append(' ').append(k.id).append('=').append(config.discord(k) ? I18n.tr("common.on") : I18n.tr("common.off"));
    }
    return I18n.tr("performancemonitor.lag_tps_min_haengt_min", "b", b, "fmt", MonitorViews.fmt(config.lagTps), "lagMinutes", config.lagMinutes, "hangMinutes", config.hangMinutes, "ramPercent", config.ramPercent, "hostRamPercent", config.hostRamPercent, "diskPercent", config.diskPercent);
  }

  // ---------------------------------------------------------------- Dashboard

  public AlertCenter alerts() {
    return alerts;
  }

  public MonitorViews views() {
    return views;
  }
}
