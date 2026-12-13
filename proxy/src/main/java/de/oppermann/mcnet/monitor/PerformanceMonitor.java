package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.UpdateChecker;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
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

  /** Spalten einer Server-Zeile (Spalte 0 ist die Zeit in Sekunden). */
  public static final List<String> SERVER_FIELDS = List.of("tps", "mspt", "p95", "cpu", "mem", "memMax", "players",
      "chunks", "entities");
  /** Spalten einer Knoten-Zeile: CPU in % aller Kerne, RAM belegt/gesamt (MB), Platte in %. */
  public static final List<String> HOST_FIELDS = List.of("cpu", "mem", "memMax", "disk");

  static final long FINE_KEEP = 24 * 3600;
  static final long COARSE_STEP = 600;
  static final long COARSE_KEEP = 7 * 24 * 3600;

  public enum Kind {
    LAG("lag", "Lag"),
    CRASH("crash", "Absturz / hängt"),
    RAM("ram", "RAM fast voll"),
    DISK("disk", "Platte fast voll");

    public final String id;
    public final String label;

    Kind(String id, String label) {
      this.id = id;
      this.label = label;
    }

    static Kind of(String id) {
      for (Kind k : values()) {
        if (k.id.equals(id)) {
          return k;
        }
      }
      return null;
    }
  }

  /** Eine Warnung; ended = 0 solange sie aktiv ist. */
  public record Alert(Kind kind, String subject, String text, long since, long ended) {
    Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("kind", kind.id);
      m.put("label", kind.label);
      m.put("subject", subject);
      m.put("text", text);
      m.put("since", since);
      if (ended > 0) {
        m.put("ended", ended);
      }
      return m;
    }
  }

  /** Grenzwerte und Discord-Schalter. */
  public static final class Config {
    final Map<Kind, Boolean> discord = new ConcurrentHashMap<>();
    public volatile double lagTps = 15;
    volatile int lagMinutes = 3;
    volatile int hangMinutes = 3;
    public volatile int ramPercent = 95;
    volatile int hostRamPercent = 95;
    public volatile int diskPercent = 90;

    Config() {
      for (Kind k : Kind.values()) {
        discord.put(k, true); // wie bisher: alles nach Discord
      }
    }

    public boolean discord(Kind k) {
      return discord.getOrDefault(k, true);
    }

    public Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      Map<String, Object> d = new LinkedHashMap<>();
      for (Kind k : Kind.values()) {
        d.put(k.id, discord(k));
      }
      m.put("discord", d);
      m.put("lagTps", lagTps);
      m.put("lagMinutes", lagMinutes);
      m.put("hangMinutes", hangMinutes);
      m.put("ramPercent", ramPercent);
      m.put("hostRamPercent", hostRamPercent);
      m.put("diskPercent", diskPercent);
      return m;
    }

    /** Übernimmt die bekannten Felder (mit Plausibilitätsgrenzen). */
    void apply(Map<String, Object> m) {
      Map<String, Object> d = Json.obj(m.get("discord"));
      for (Kind k : Kind.values()) {
        if (d.get(k.id) instanceof Boolean b) {
          discord.put(k, b);
        }
      }
      if (m.get("lagTps") instanceof Number n) {
        lagTps = clamp(n.doubleValue(), 1, 19.5);
      }
      if (m.get("lagMinutes") instanceof Number n) {
        lagMinutes = (int) clamp(n.intValue(), 1, 60);
      }
      if (m.get("hangMinutes") instanceof Number n) {
        hangMinutes = (int) clamp(n.intValue(), 1, 60);
      }
      if (m.get("ramPercent") instanceof Number n) {
        ramPercent = (int) clamp(n.intValue(), 50, 100);
      }
      if (m.get("hostRamPercent") instanceof Number n) {
        hostRamPercent = (int) clamp(n.intValue(), 50, 100);
      }
      if (m.get("diskPercent") instanceof Number n) {
        diskPercent = (int) clamp(n.intValue(), 50, 100);
      }
    }

    private static double clamp(double v, double min, double max) {
      return Math.max(min, Math.min(max, v));
    }
  }

  // ================================================================ Zeitreihe

  /** Minutenwerte (24 h) und 10-Minuten-Mittel (7 Tage); NaN = kein Wert. */
  public static final class Series {
    final int width;
    final ArrayDeque<double[]> fine = new ArrayDeque<>();
    final ArrayDeque<double[]> coarse = new ArrayDeque<>();
    private long bucket = Long.MIN_VALUE;
    private double[] sum;
    private int[] count;
    volatile boolean dirty;

    public Series(int fields) {
      this.width = fields + 1;
    }

    public synchronized void add(double[] row) {
      long t = (long) row[0];
      fine.addLast(row);
      long b = Math.floorDiv(t, COARSE_STEP) * COARSE_STEP;
      if (b != bucket) {
        flush();
        bucket = b;
        sum = new double[width];
        count = new int[width];
      }
      for (int i = 1; i < width; i++) {
        if (!Double.isNaN(row[i])) {
          sum[i] += row[i];
          count[i]++;
        }
      }
      prune(t);
      dirty = true;
    }

    private void flush() {
      double[] avg = partial();
      if (avg != null) {
        coarse.addLast(avg);
      }
    }

    /** Mittel des angefangenen 10-Minuten-Blocks oder null. */
    private double[] partial() {
      if (sum == null) {
        return null;
      }
      double[] avg = new double[width];
      avg[0] = bucket;
      boolean any = false;
      for (int i = 1; i < width; i++) {
        avg[i] = count[i] == 0 ? Double.NaN : sum[i] / count[i];
        any |= count[i] > 0;
      }
      return any ? avg : null;
    }

    private void prune(long now) {
      while (!fine.isEmpty() && fine.peekFirst()[0] < now - FINE_KEEP) {
        fine.removeFirst();
      }
      while (!coarse.isEmpty() && coarse.peekFirst()[0] < now - COARSE_KEEP) {
        coarse.removeFirst();
      }
    }

    /** Zeilen der letzten range Sekunden: bis 24 h minutengenau, darüber 10-Minuten-Mittel. */
    public synchronized List<double[]> query(long range, long now) {
      List<double[]> out = new ArrayList<>();
      long from = now - range;
      if (range <= FINE_KEEP) {
        for (double[] r : fine) {
          if (r[0] >= from) {
            out.add(r);
          }
        }
        return out;
      }
      for (double[] r : coarse) {
        if (r[0] >= from) {
          out.add(r);
        }
      }
      double[] p = partial();
      if (p != null) {
        out.add(p);
      }
      return out;
    }

    public synchronized double[] last() {
      return fine.peekLast();
    }

    synchronized List<double[]> tail(int n) {
      List<double[]> all = new ArrayList<>(fine);
      return all.subList(Math.max(0, all.size() - n), all.size());
    }

    public synchronized String toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("fine", rows(fine));
      m.put("coarse", rows(coarse));
      return Json.write(m);
    }

    public synchronized void load(String json, long now) {
      Map<String, Object> m = Json.obj(Json.parse(json));
      read(Json.arr(m.get("fine")), fine);
      read(Json.arr(m.get("coarse")), coarse);
      prune(now);
    }

    private void read(List<Object> src, Deque<double[]> dst) {
      for (Object o : src) {
        List<Object> l = Json.arr(o);
        if (l.size() != width) {
          continue; // anderes Format (neue Spalten) – alten Wert verwerfen
        }
        double[] r = new double[width];
        for (int i = 0; i < width; i++) {
          r[i] = l.get(i) instanceof Number n ? n.doubleValue() : Double.NaN;
        }
        dst.addLast(r);
      }
    }
  }

  static List<Object> rows(Iterable<double[]> rows) {
    List<Object> out = new ArrayList<>();
    for (double[] r : rows) {
      out.add(row(r));
    }
    return out;
  }

  /** Zeile für JSON: Zeit ganzzahlig, Werte auf eine Nachkommastelle, NaN → null. */
  public static List<Object> row(double[] r) {
    List<Object> l = new ArrayList<>(r.length);
    l.add((long) r[0]);
    for (int i = 1; i < r.length; i++) {
      l.add(Double.isNaN(r[i]) ? null : Math.round(r[i] * 10) / 10.0);
    }
    return l;
  }

  // ================================================================ Auslesen

  private static final Pattern LIST = Pattern.compile("There are (\\d+)");
  private static final Pattern TICK_RATE = Pattern.compile("Target tick rate: ([0-9]+(?:[.,][0-9]+)?)");
  private static final Pattern TICK_AVG = Pattern.compile("Average time per tick: ([0-9]+(?:[.,][0-9]+)?) ?ms");
  private static final Pattern TICK_PCT = Pattern.compile(
      "P50: ([0-9]+(?:[.,][0-9]+)?) ?ms,? P95: ([0-9]+(?:[.,][0-9]+)?) ?ms");
  private static final Pattern MSPT = Pattern.compile(
      "([0-9]+(?:\\.[0-9]+)?)/([0-9]+(?:\\.[0-9]+)?)/([0-9]+(?:\\.[0-9]+)?)");
  private static final Pattern COUNT = Pattern.compile("count: (\\d+)");
  private static final Pattern CHUNKS = Pattern.compile("Total: ?(\\d+)");

  static String clean(String s) {
    return s == null ? "" : s.replaceAll("§.", "").replaceAll("\u001b\\[[0-9;]*[A-Za-z]", "");
  }

  public static boolean unknown(String out) {
    String s = clean(out).toLowerCase(Locale.ROOT);
    return s.contains("unknown or incomplete command") || s.contains("unknown command")
        || s.contains("incorrect argument for command");
  }

  static double num(String s) {
    return Double.parseDouble(s.replace(',', '.'));
  }

  public static double players(String out) {
    Matcher m = LIST.matcher(clean(out));
    return m.find() ? Integer.parseInt(m.group(1)) : Double.NaN;
  }

  /** /tick query → {Ziel-TPS, Ø ms, P50, P95}; NaN wo nichts steht; null wenn eingefroren/Sprint. */
  public static double[] tickQuery(String out) {
    String s = clean(out);
    String lower = s.toLowerCase(Locale.ROOT);
    if (lower.contains("frozen") || lower.contains("sprinting")) {
      return null; // kein normaler Betrieb – keine Lag-Aussage möglich
    }
    double[] r = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    Matcher m = TICK_RATE.matcher(s);
    if (m.find()) {
      r[0] = num(m.group(1));
    }
    m = TICK_AVG.matcher(s);
    if (m.find()) {
      r[1] = num(m.group(1));
    }
    m = TICK_PCT.matcher(s);
    if (m.find()) {
      r[2] = num(m.group(1));
      r[3] = num(m.group(2));
    }
    return r;
  }

  /** Paper /mspt: "avg/min/max" für 5s, 10s, 1m → Ø und Max der letzten Minute. */
  public static double[] paperMspt(String out) {
    Matcher m = MSPT.matcher(clean(out));
    double[] last = null;
    while (m.find()) {
      last = new double[] {num(m.group(1)), num(m.group(3))};
    }
    return last;
  }

  public static double count(String out) {
    String s = clean(out);
    Matcher m = COUNT.matcher(s);
    if (m.find()) {
      return Integer.parseInt(m.group(1));
    }
    return s.contains("Test failed") ? 0 : Double.NaN;
  }

  /** /paper chunkinfo *: bei mehreren Welten ist die Summe die größte "Total"-Zahl. */
  public static double chunks(String out) {
    Matcher m = CHUNKS.matcher(clean(out));
    double max = Double.NaN;
    while (m.find()) {
      double v = Integer.parseInt(m.group(1));
      max = Double.isNaN(max) ? v : Math.max(max, v);
    }
    return max;
  }

  /** Erste "cpu"-Zeile aus /proc/stat → {belegt, gesamt} in Ticks. */
  public static long[] cpuTicks(String line) {
    String[] p = line.trim().split("\\s+");
    if (p.length < 5 || !p[0].equals("cpu")) {
      return null;
    }
    long total = 0;
    long idle = 0;
    for (int i = 1; i < p.length && i <= 8; i++) {
      long v = Long.parseLong(p[i]);
      total += v;
      if (i == 4 || i == 5) {
        idle += v; // idle + iowait
      }
    }
    return new long[] {total - idle, total};
  }

  public static double cpuPercent(long[] before, long[] after) {
    if (before == null || after == null || after[1] <= before[1]) {
      return Double.NaN;
    }
    return 100.0 * (after[0] - before[0]) / (after[1] - before[1]);
  }

  /** Ausgabe des Mess-Jobs auf einem Knoten ohne Proxmox → {CPU %, RAM belegt, RAM gesamt}. */
  public static double[] parseHostJob(String out) {
    List<long[]> cpu = new ArrayList<>();
    double total = Double.NaN;
    double avail = Double.NaN;
    for (String line : out.split("\n")) {
      String l = line.trim();
      if (l.startsWith("cpu ")) {
        cpu.add(cpuTicks(l));
      } else if (l.startsWith("MemTotal:")) {
        total = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024.0;
      } else if (l.startsWith("MemAvailable:")) {
        avail = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024.0;
      }
    }
    double pct = cpu.size() >= 2 ? cpuPercent(cpu.get(0), cpu.get(cpu.size() - 1)) : Double.NaN;
    return new double[] {pct, total - avail, total};
  }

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

  private final ServerManager mgr;
  private final Path dir;
  private final Logger log;
  public final Config config = new Config();
  private final Map<String, Series> series = new ConcurrentHashMap<>();
  private final Map<String, Live> live = new ConcurrentHashMap<>();
  private final Map<String, HostLive> hosts = new ConcurrentHashMap<>();
  private final Map<String, Alert> active = new ConcurrentHashMap<>();
  private final Deque<Alert> history = new ArrayDeque<>();
  private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  private volatile BiConsumer<String, String> discord = (a, b) -> { };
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
          Kind k = Kind.of(Json.str(h, "kind"));
          if (k != null) {
            history.addLast(new Alert(k, Json.str(h, "subject"), Json.str(h, "text"), lng(h.get("since")),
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
          Series s = new Series(key.startsWith("node-") ? HOST_FIELDS.size() : SERVER_FIELDS.size());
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
      for (Map.Entry<String, Series> e : series.entrySet()) {
        if (e.getValue().dirty) {
          e.getValue().dirty = false;
          write(dir.resolve(e.getKey() + ".json"), e.getValue().toJson());
        }
      }
      saveAlerts();
    } catch (IOException e) {
      log.warn("Leistungsdaten speichern fehlgeschlagen: " + e.getMessage());
    }
  }

  private synchronized void saveAlerts() throws IOException {
    if (dir == null) {
      return;
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("config", config.toJson());
    List<Object> h = new ArrayList<>();
    for (Alert a : history) {
      h.add(a.toJson());
    }
    m.put("history", h);
    write(dir.resolve("alerts.json"), Json.write(m));
  }

  private static void write(Path p, String text) throws IOException {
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

  public Series series(String key) {
    return series.get(key);
  }

  public Series seriesFor(String key, int fields) {
    return series.computeIfAbsent(key, k -> new Series(fields));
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
    for (Kind k : List.of(Kind.LAG, Kind.RAM, Kind.CRASH)) {
      resolve(k, s.name, null);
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
      mgr.refreshVersion(s); // echte Version für "LATEST"-Server nachholen
    }
    List<String> cmds = plan(s, l.unsupported);
    List<String> out = null;
    try {
      out = rcon.run(s, cmds);
    } catch (IOException | RuntimeException e) {
      if (l.rconSeen) {
        l.rconFails++;
        if (l.rconFails >= config.hangMinutes) {
          raise(Kind.CRASH, s.name, "🧊 **" + s.name + "** reagiert nicht mehr (seit " + l.rconFails + " min)", null);
        }
      }
    }
    Double tps = null;
    if (out != null) {
      l.rconFails = 0;
      l.rconSeen = true;
      resolve(Kind.CRASH, s.name, "✅ **" + s.name + "** reagiert wieder");
      double[] tq = null;
      double[] mspt = null;
      for (int i = 0; i < cmds.size() && i < out.size(); i++) {
        String c = cmds.get(i);
        String o = out.get(i);
        if (unknown(o)) {
          if (!c.equals("list")) {
            l.unsupported.add(c);
          }
          continue;
        }
        switch (c) {
          case "list" -> {
            row[7] = players(o);
            if (s.direct() && !Double.isNaN(row[7])) {
              s.directPlayers = (int) row[7];
            }
          }
          case "tick query" -> tq = tickQuery(o);
          case "mspt" -> mspt = paperMspt(o);
          case "paper chunkinfo *" -> row[8] = chunks(o);
          case "execute if entity @e" -> row[9] = count(o);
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
    String t = fmt(tps);
    if (tps < config.lagTps) {
      l.lowTps++;
      if (l.lowTps >= config.lagMinutes) {
        raise(Kind.LAG, name, "🐢 **" + name + "** laggt: TPS " + t
            + (Double.isNaN(mspt) ? "" : " · " + Math.round(mspt) + " ms pro Tick")
            + " (seit " + l.lowTps + " min unter " + fmt(config.lagTps) + ")", null);
      }
    } else {
      l.lowTps = 0;
      if (tps >= Math.min(19.5, config.lagTps + 3)) {
        resolve(Kind.LAG, name, "✅ **" + name + "** läuft wieder flüssig (TPS " + t + ")");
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
        raise(Kind.RAM, name, "🧠 **" + name + "** braucht fast den ganzen RAM: " + gb(mem) + " / " + gb(max)
            + " (" + Math.round(pct) + " %) – Absturz droht", null);
      }
    } else {
      l.highRam = 0;
      if (pct < config.ramPercent - 5) {
        resolve(Kind.RAM, name, "✅ RAM von **" + name + "** wieder im grünen Bereich (" + Math.round(pct) + " %)");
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
          raise(Kind.RAM, subject, "🧠 Knoten **" + lbl + "** hat kaum noch freien RAM: " + gb(row[2]) + " / "
              + gb(row[3]) + " belegt", null);
        }
      } else {
        h.highRam = 0;
        if (pct < config.hostRamPercent - 5) {
          resolve(Kind.RAM, subject, "✅ RAM auf **" + lbl + "** wieder entspannt (" + Math.round(pct) + " %)");
        }
      }
    }
    if (!Double.isNaN(row[4])) {
      if (row[4] >= config.diskPercent) {
        raise(Kind.DISK, subject, "💾 Platte auf **" + lbl + "** ist zu " + Math.round(row[4]) + " % voll", null);
      } else if (row[4] < config.diskPercent - 3) {
        resolve(Kind.DISK, subject, "✅ Platte auf **" + lbl + "** wieder bei " + Math.round(row[4]) + " %");
      }
    }
  }

  /** Standard-Messung eines Knotens. */
  private double[] probeHost(NodeRegistry.Node n, long minute) throws IOException {
    if (n.local()) {
      HostLive h = hosts.computeIfAbsent(n.name, k -> new HostLive());
      long[] now = null;
      try {
        now = cpuTicks(Files.readAllLines(Path.of("/proc/stat")).get(0));
      } catch (IOException | RuntimeException e) {
        // kein /proc – CPU bleibt leer
      }
      double cpu = cpuPercent(h.cpu, now);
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
    double[] v = parseHostJob(r.output());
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

  private static String key(Kind k, String subject) {
    return k.id + ":" + subject;
  }

  /** Warnung setzen (nur beim ersten Mal melden). */
  public void raise(Kind k, String subject, String text, String logs) {
    synchronized (this) {
      Alert a = active.get(key(k, subject));
      if (a != null) {
        active.put(key(k, subject), new Alert(k, subject, text, a.since(), 0)); // Text aktualisieren
        return;
      }
      active.put(key(k, subject), new Alert(k, subject, text, now(), 0));
    }
    log.warn("Warnung: " + text.replace("**", ""));
    if (config.discord(k)) {
      send(text, logs);
    }
  }

  /** Warnung aufheben; okText null = still. */
  void resolve(Kind k, String subject, String okText) {
    Alert a;
    synchronized (this) {
      a = active.remove(key(k, subject));
      if (a == null) {
        return;
      }
      remember(new Alert(k, subject, a.text(), a.since(), now()));
    }
    if (okText != null && config.discord(k)) {
      send(okText, null);
    }
  }

  /** Einmaliges Ereignis (z. B. Absturz): kommt in den Verlauf und – je nach Einstellung – nach Discord. */
  public void event(Kind k, String subject, String text, String logs) {
    synchronized (this) {
      Alert hang = active.remove(key(k, subject));
      long t = now();
      remember(new Alert(k, subject, hang != null ? hang.text() : text, hang != null ? hang.since() : t, t));
      if (hang != null) {
        remember(new Alert(k, subject, text, t, t));
      }
    }
    if (config.discord(k)) {
      send(text, logs);
    }
  }

  private void remember(Alert a) {
    history.addFirst(a);
    while (history.size() > 100) {
      history.removeLast();
    }
    try {
      saveAlerts();
    } catch (IOException e) {
      log.debug("alerts.json: " + e.getMessage());
    }
  }

  private void send(String text, String logs) {
    try {
      discord.accept(text, logs);
    } catch (RuntimeException e) {
      // Discord darf die Überwachung nie stören
    }
  }

  public synchronized List<Alert> activeAlerts() {
    List<Alert> l = new ArrayList<>(active.values());
    l.sort((a, b) -> Long.compare(b.since(), a.since()));
    return l;
  }

  public synchronized List<Alert> history(int n) {
    return new ArrayList<>(history).subList(0, Math.min(n, history.size()));
  }

  /** Einstellungen ändern; liefert eine kurze Beschreibung fürs Protokoll. */
  public String setConfig(Map<String, Object> m) {
    config.apply(m);
    try {
      saveAlerts();
    } catch (IOException e) {
      log.warn("alerts.json speichern: " + e.getMessage());
    }
    StringBuilder b = new StringBuilder("Discord:");
    for (Kind k : Kind.values()) {
      b.append(' ').append(k.id).append('=').append(config.discord(k) ? "an" : "aus");
    }
    return b + " · Lag <" + fmt(config.lagTps) + " TPS/" + config.lagMinutes + " min · hängt " + config.hangMinutes
        + " min · RAM " + config.ramPercent + "/" + config.hostRamPercent + " % · Platte " + config.diskPercent + " %";
  }

  // ---------------------------------------------------------------- Dashboard

  static String fmt(double v) {
    return String.format(Locale.GERMANY, "%.1f", v);
  }

  static String gb(double mb) {
    return String.format(Locale.GERMANY, "%.1f GB", mb / 1024);
  }

  private Map<String, Object> current(Series s, List<String> fields, int sparkIndex) {
    Map<String, Object> m = new LinkedHashMap<>();
    if (s == null) {
      return m;
    }
    double[] last = s.last();
    if (last != null && now() - last[0] <= 180) {
      List<Object> r = row(last);
      for (int i = 0; i < fields.size(); i++) {
        m.put(fields.get(i), r.get(i + 1));
      }
      m.put("t", r.get(0));
    }
    List<Object> spark = new ArrayList<>();
    for (double[] r : s.tail(60)) {
      spark.add(Double.isNaN(r[sparkIndex]) ? null : Math.round(r[sparkIndex] * 10) / 10.0);
    }
    m.put("spark", spark);
    return m;
  }

  /** Übersicht für die Leistungs-Seite. */
  public Map<String, Object> overview() {
    List<Object> srv = new ArrayList<>();
    for (ManagedServer s : mgr.all()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", s.name);
      m.put("status", mgr.isPending(s.name) ? "starting" : s.running ? "running" : "sleeping");
      m.put("node", s.node);
      m.put("type", s.type.id());
      m.put("ram", s.ram);
      m.put("now", current(series.get(serverKey(s.name)), SERVER_FIELDS, 1));
      srv.add(m);
    }
    List<Object> hs = new ArrayList<>();
    for (NodeRegistry.Node n : mgr.nodes().all()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", n.name);
      m.put("label", label(n));
      m.put("online", n.local() || (n.online && !n.poweredOff));
      m.put("now", current(series.get(nodeKey(n.name)), HOST_FIELDS, 1));
      hs.add(m);
    }
    List<Object> act = new ArrayList<>();
    for (Alert a : activeAlerts()) {
      act.add(a.toJson());
    }
    List<Object> rec = new ArrayList<>();
    for (Alert a : history(30)) {
      rec.add(a.toJson());
    }
    List<Object> kinds = new ArrayList<>();
    for (Kind k : Kind.values()) {
      kinds.add(Map.of("id", k.id, "label", k.label));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("servers", srv);
    out.put("hosts", hs);
    out.put("active", act);
    out.put("recent", rec);
    out.put("config", config.toJson());
    out.put("kinds", kinds);
    out.put("now", now());
    return out;
  }

  static long rangeSeconds(String r) {
    return switch (r == null ? "6h" : r) {
      case "1h" -> 3600;
      case "24h" -> 24 * 3600;
      case "7d" -> 7 * 24 * 3600;
      default -> 6 * 3600;
    };
  }

  /** Zeitreihe für ein Diagramm. */
  public Map<String, Object> seriesJson(String kind, String name, String range) {
    boolean node = "node".equals(kind);
    if (name == null || (node ? mgr.nodes().get(name) == null : mgr.get(name) == null)) {
      throw new UserException(node ? "Knoten gibt es nicht." : "Server gibt es nicht.");
    }
    long r = rangeSeconds(range);
    Series s = series.get(node ? nodeKey(name) : serverKey(name));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("fields", node ? HOST_FIELDS : SERVER_FIELDS);
    out.put("from", now() - r);
    out.put("to", now());
    out.put("step", r > FINE_KEEP ? COARSE_STEP : 60);
    out.put("rows", s == null ? List.of() : rows(s.query(r, now())));
    out.put("config", config.toJson());
    if (!node) {
      ManagedServer ms = mgr.get(name);
      out.put("ramLimit", MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(ms.ram)) / 1048576);
    }
    return out;
  }
}
