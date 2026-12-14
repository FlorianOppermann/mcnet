package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;

/**
 * Spielerstatistik aus den Welten: Minecraft schreibt pro Spieler world/stats/&lt;uuid&gt;.json und
 * world/advancements/&lt;uuid&gt;.json (ab 26.x auch world/players/…). mcnet liest sie regelmäßig von den
 * Servern, die gelaufen sind, und baut daraus Ranglisten pro Server und fürs ganze Netzwerk – gesamt
 * und für die laufende Woche (Stand am Montag 0 Uhr als Ausgangswert). Die Spielzeit kommt aus
 * {@link Stats} (zählt am Proxy mit, auch in der Lobby).
 */
public final class GameStats {
  private final GameStatsWeb web = new GameStatsWeb(this);


  public static final long SCAN_INTERVAL_MS = 10 * 60_000L;

  private final ServerManager mgr;
  private final PlaytimeStats play;
  private final Path file;
  private final Logger log;
  private final ZoneId zone;
  /** uuid → Name (vom Proxy und aus usercache.json). */
  private final Map<String, String> names = new HashMap<>();
  /** klein geschriebener Name → Schreibweise. */
  private final Map<String, String> display = new HashMap<>();
  /** Server → Spieler → Wert → Stand. */
  private final Map<String, Map<String, Map<String, Long>>> cur = new HashMap<>();
  /** Dasselbe am Wochenanfang (inkl. Spielzeit, Server "lobby" eingeschlossen). */
  private final Map<String, Map<String, Map<String, Long>>> base = new HashMap<>();
  private final Set<String> pending = new LinkedHashSet<>();
  private final AtomicBoolean scanning = new AtomicBoolean();
  private String week;
  private String installWeek;
  private boolean publicPage = true;
  private long lastScan;
  private boolean dirty;
  /** Für Tests: Uhr. */
  public java.util.function.LongSupplier clock = System::currentTimeMillis;

  public GameStats(ServerManager mgr, PlaytimeStats play, Path file, Logger log, String timezone) {
    this.mgr = mgr;
    this.play = play;
    this.file = file;
    this.log = log;
    ZoneId z;
    try {
      z = ZoneId.of(timezone);
    } catch (RuntimeException e) {
      z = ZoneId.systemDefault();
    }
    this.zone = z;
    load();
  }

  // ================================================================ Speichern

  private void load() {
    if (file == null || !Files.exists(file)) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
      week = Json.str(root, "week");
      installWeek = Json.str(root, "installWeek");
      publicPage = !Boolean.FALSE.equals(root.get("public"));
      lastScan = root.get("lastScan") instanceof Number n ? n.longValue() : 0;
      Json.obj(root.get("names")).forEach((k, v) -> names.put(k, String.valueOf(v)));
      Json.obj(root.get("display")).forEach((k, v) -> display.put(k, String.valueOf(v)));
      readTable(Json.obj(root.get("cur")), cur);
      readTable(Json.obj(root.get("base")), base);
      for (Object o : Json.arr(root.get("pending"))) {
        pending.add(String.valueOf(o));
      }
    } catch (IOException | RuntimeException e) {
      log.warn("gamestats.json nicht lesbar – Spielerstatistik startet neu: " + e.getMessage());
    }
  }

  private static void readTable(Map<String, Object> in, Map<String, Map<String, Map<String, Long>>> out) {
    for (Map.Entry<String, Object> s : in.entrySet()) {
      Map<String, Map<String, Long>> players = new HashMap<>();
      for (Map.Entry<String, Object> p : Json.obj(s.getValue()).entrySet()) {
        Map<String, Long> vals = new HashMap<>();
        Json.obj(p.getValue()).forEach((k, v) -> {
          if (v instanceof Number n) {
            vals.put(k, n.longValue());
          }
        });
        players.put(p.getKey(), vals);
      }
      out.put(s.getKey(), players);
    }
  }

  public synchronized void save() {
    if (file == null || !dirty) {
      return;
    }
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("week", week);
    root.put("installWeek", installWeek);
    root.put("public", publicPage);
    root.put("lastScan", lastScan);
    root.put("pending", new ArrayList<>(pending));
    root.put("names", new LinkedHashMap<>(names));
    root.put("display", new LinkedHashMap<>(display));
    root.put("cur", cur);
    root.put("base", base);
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      dirty = false;
    } catch (IOException e) {
      log.warn("gamestats.json konnte nicht gespeichert werden: " + e.getMessage());
    }
  }

  // ================================================================ Ereignisse

  /** Spieler kommt übers Proxy – merkt sich uuid → Name (Statistikdateien kennen nur die uuid). */
  public synchronized void seen(java.util.UUID id, String name) {
    String u = id.toString();
    if (!name.equals(names.get(u))) {
      names.put(u, name);
      dirty = true;
    }
    display.put(name.toLowerCase(Locale.ROOT), name);
  }

  public synchronized boolean publicPage() {
    return publicPage;
  }

  public synchronized void setPublicPage(boolean on) {
    publicPage = on;
    dirty = true;
  }

  public synchronized void forget(String server) {
    if (cur.remove(server) != null | base.remove(server) != null | pending.remove(server)) {
      dirty = true;
    }
  }

  public synchronized long lastScan() {
    return lastScan;
  }

  public static String weekId(ZonedDateTime t) {
    return t.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
  }

  private ZonedDateTime now() {
    return ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(clock.getAsLong()), zone);
  }

  /**
   * Jede Minute: laufende Server vormerken, Wochenwechsel, Spielzeit-Ausgangswerte; alle 10 Minuten
   * (und gleich beim ersten Mal für alle Server) die Dateien der vorgemerkten Server lesen.
   */
  public void tick() {
    boolean first;
    synchronized (this) {
      first = installWeek == null;
      String w = weekId(now());
      if (first) {
        installWeek = w;
        week = w;
        for (ManagedServer s : mgr.all()) {
          pending.add(s.name);
        }
        dirty = true;
      } else if (!w.equals(week)) {
        rollWeek(w);
      }
      for (ManagedServer s : mgr.all()) {
        if (s.running && pending.add(s.name)) {
          dirty = true;
        }
      }
      ensurePlayBase();
      if (pending.isEmpty() || (!first && clock.getAsLong() - lastScan < SCAN_INTERVAL_MS)) {
        return;
      }
    }
    if (!scanning.compareAndSet(false, true)) {
      return;
    }
    Thread t = new Thread(() -> {
      try {
        scanPending();
      } finally {
        scanning.set(false);
      }
    }, "mcnet-gamestats");
    t.setDaemon(true);
    t.start();
  }

  /** Neue Woche: aktueller Stand wird Ausgangswert. */
  private void rollWeek(String w) {
    base.clear();
    for (Map.Entry<String, Map<String, Map<String, Long>>> s : cur.entrySet()) {
      Map<String, Map<String, Long>> copy = new HashMap<>();
      s.getValue().forEach((p, v) -> copy.put(p, new HashMap<>(v)));
      base.put(s.getKey(), copy);
    }
    play.playtimes().forEach((p, servers) -> servers.forEach((srv, sec) ->
        base.computeIfAbsent(srv, k -> new HashMap<>()).computeIfAbsent(p, k -> new HashMap<>()).put(Metrics.PLAYTIME, sec)));
    week = w;
    dirty = true;
  }

  private void ensurePlayBase() {
    play.playtimes().forEach((p, servers) -> servers.forEach((srv, sec) -> ensureBase(srv, p, Metrics.PLAYTIME, sec)));
  }

  /** Fehlt ein Ausgangswert, ist das neu in dieser Woche (0) – außer in der Woche, in der mcnet anfing zu zählen. */
  private void ensureBase(String server, String player, String metric, long current) {
    Map<String, Long> b = base.computeIfAbsent(server, k -> new HashMap<>()).computeIfAbsent(player, k -> new HashMap<>());
    Long old = b.get(metric);
    if (old == null) {
      b.put(metric, week != null && week.equals(installWeek) ? current : 0L);
      dirty = true;
    } else if (current < old) {
      b.put(metric, 0L); // Welt zurückgesetzt
      dirty = true;
    }
  }

  void scanPending() {
    List<String> todo;
    synchronized (this) {
      todo = new ArrayList<>(pending);
    }
    for (String name : todo) {
      ManagedServer s = mgr.get(name);
      if (s == null) {
        forget(name);
        continue;
      }
      if (mgr.isBusy(name)) {
        continue; // nächstes Mal
      }
      boolean wasRunning = s.running;
      try {
        Map<String, Map<String, Long>> read = read(s);
        synchronized (this) {
          apply(name, read);
          if (!wasRunning) {
            pending.remove(name);
          }
        }
      } catch (IOException | RuntimeException e) {
        log.debug("Spielerstatistik " + name + ": " + e.getMessage());
        synchronized (this) {
          if (!wasRunning) {
            pending.remove(name); // Knoten weg o. Ä. – beim nächsten Lauf wieder
          }
        }
      }
    }
    synchronized (this) {
      lastScan = clock.getAsLong();
      dirty = true;
    }
    save();
  }

  private void apply(String server, Map<String, Map<String, Long>> read) {
    cur.put(server, read);
    read.forEach((p, vals) -> vals.forEach((m, v) -> ensureBase(server, p, m, v)));
    dirty = true;
  }

  // ================================================================ Dateien lesen

  /** Liest alle Statistik- und Fortschrittsdateien eines Servers: Spieler (klein) → Wert → Stand. */
  Map<String, Map<String, Long>> read(ManagedServer s) throws IOException {
    ServerFiles fs = mgr.filesOf(s);
    String level = LiveMap.levelName(fs, s.name);
    Map<String, String> cache = StatsFiles.usercache(fs, s.name);
    Map<String, Map<String, Long>> out = new HashMap<>();
    for (String dir : List.of(level + "/stats", level + "/players/stats")) {
      for (Map.Entry<String, byte[]> f : StatsFiles.jsonFiles(fs, s.name + "/" + dir).entrySet()) {
        String player = player(f.getKey(), cache);
        if (player == null) {
          continue;
        }
        try {
          Map<String, Long> v = StatsFiles.parseStats(new String(f.getValue(), StandardCharsets.UTF_8));
          if (!v.isEmpty()) {
            out.computeIfAbsent(player, k -> new HashMap<>()).putAll(v);
          }
        } catch (RuntimeException e) {
          log.debug("Statistik " + s.name + "/" + f.getKey() + ": " + e.getMessage());
        }
      }
    }
    for (String dir : List.of(level + "/advancements", level + "/players/advancements")) {
      for (Map.Entry<String, byte[]> f : StatsFiles.jsonFiles(fs, s.name + "/" + dir).entrySet()) {
        String player = player(f.getKey(), cache);
        if (player == null) {
          continue;
        }
        try {
          long n = StatsFiles.countAdvancements(new String(f.getValue(), StandardCharsets.UTF_8));
          out.computeIfAbsent(player, k -> new HashMap<>()).put("advancements", n);
        } catch (RuntimeException e) {
          log.debug("Fortschritte " + s.name + "/" + f.getKey() + ": " + e.getMessage());
        }
      }
    }
    return out;
  }

  private String player(String uuid, Map<String, String> cache) {
    String name;
    synchronized (this) {
      name = names.get(uuid);
      if (name == null) {
        name = cache.get(uuid);
        if (name != null) {
          names.put(uuid, name);
          dirty = true;
        }
      }
      if (name != null) {
        display.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
      }
    }
    return name == null ? null : name.toLowerCase(Locale.ROOT);
  }

  // ================================================================ Abfragen

  /** Server mit Daten (ohne Lobby), alphabetisch. */
  public synchronized List<String> servers() {
    TreeSet<String> s = new TreeSet<>(cur.keySet());
    for (ManagedServer m : mgr.all()) {
      s.add(m.name);
    }
    return new ArrayList<>(s);
  }

  /** Wert eines Spielers – server null = ganzes Netzwerk. */
  private long value(String player, String metric, String server, boolean weekly, Map<String, Map<String, Long>> pt) {
    long sum = 0;
    if (metric.equals(Metrics.PLAYTIME)) {
      Map<String, Long> per = pt.getOrDefault(player, Map.of());
      for (Map.Entry<String, Long> e : per.entrySet()) {
        if (server == null || server.equals(e.getKey())) {
          sum += weekly ? Math.max(0, e.getValue() - baseOf(e.getKey(), player, metric, e.getValue())) : e.getValue();
        }
      }
      return sum;
    }
    for (Map.Entry<String, Map<String, Map<String, Long>>> s : cur.entrySet()) {
      if (server != null && !server.equals(s.getKey())) {
        continue;
      }
      Long v = s.getValue().getOrDefault(player, Map.of()).get(metric);
      if (v != null) {
        sum += weekly ? Math.max(0, v - baseOf(s.getKey(), player, metric, v)) : v;
      }
    }
    return sum;
  }

  private long baseOf(String server, String player, String metric, long current) {
    Long b = base.getOrDefault(server, Map.of()).getOrDefault(player, Map.of()).get(metric);
    if (b == null) {
      return week != null && week.equals(installWeek) ? current : 0;
    }
    return b;
  }

  private Set<String> players(Map<String, Map<String, Long>> pt) {
    Set<String> all = new TreeSet<>(pt.keySet());
    cur.values().forEach(m -> all.addAll(m.keySet()));
    return all;
  }

  private String nameOf(String lower) {
    String d = display.get(lower);
    if (d == null) {
      d = play.displayName(lower);
    }
    return d == null ? lower : d;
  }

  public record Row(String name, long value, String text) {
    Map<String, Object> json() {
      return Map.of("name", name, "value", value, "text", text);
    }
  }

  /** Rangliste (ohne Nullen). */
  public List<Row> top(String metric, String server, boolean weekly, int n) {
    Metric m = Metrics.metric(metric);
    Map<String, Map<String, Long>> pt = play.playtimes();
    List<Row> rows = new ArrayList<>();
    synchronized (this) {
      for (String p : players(pt)) {
        long v = value(p, m.id(), server, weekly, pt);
        if (v > 0) {
          rows.add(new Row(nameOf(p), v, Metrics.format(m, v)));
        }
      }
    }
    rows.sort((a, b) -> a.value() != b.value() ? Long.compare(b.value(), a.value())
        : a.name().compareToIgnoreCase(b.name()));
    return rows.subList(0, Math.min(n, rows.size()));
  }

  /** Alle Werte eines Spielers: gesamt/Woche fürs Netzwerk und gesamt pro Server. Null = unbekannt. */
  public Map<String, Object> profile(String name) {
    String p = name.toLowerCase(Locale.ROOT);
    Map<String, Map<String, Long>> pt = play.playtimes();
    synchronized (this) {
      if (!players(pt).contains(p)) {
        return null;
      }
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("name", nameOf(p));
      long first = play.firstSeen(p);
      if (first > 0) {
        out.put("first", first);
      }
      List<Object> metrics = new ArrayList<>();
      for (Metric m : Metrics.METRICS) {
        long t = value(p, m.id(), null, false, pt);
        long w = value(p, m.id(), null, true, pt);
        Map<String, Object> e = new LinkedHashMap<>(m.json());
        e.put("total", t);
        e.put("week", w);
        e.put("totalText", Metrics.format(m, t));
        e.put("weekText", Metrics.format(m, w));
        e.put("rank", rank(p, m.id(), pt));
        metrics.add(e);
      }
      out.put("metrics", metrics);
      List<Object> servers = new ArrayList<>();
      Set<String> names = new TreeSet<>(cur.keySet());
      pt.getOrDefault(p, Map.of()).keySet().forEach(names::add);
      for (String s : names) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("server", s);
        Map<String, Object> vals = new LinkedHashMap<>();
        boolean any = false;
        for (Metric m : Metrics.METRICS) {
          long v = value(p, m.id(), s, false, pt);
          any |= v > 0;
          vals.put(m.id(), Metrics.format(m, v));
        }
        if (any) {
          e.put("values", vals);
          servers.add(e);
        }
      }
      out.put("servers", servers);
      return out;
    }
  }

  /** Platz im Netzwerk (gesamt), 0 = keine Wertung. */
  private int rank(String p, String metric, Map<String, Map<String, Long>> pt) {
    long mine = value(p, metric, null, false, pt);
    if (mine <= 0) {
      return 0;
    }
    int better = 0;
    for (String o : players(pt)) {
      if (!o.equals(p) && value(o, metric, null, false, pt) > mine) {
        better++;
      }
    }
    return better + 1;
  }

  /** Für Auswahllisten. */
  Map<String, Object> meta() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("metrics", Metrics.METRICS.stream().map(Metric::json).toList());
    out.put("servers", servers());
    List<String> pl = new ArrayList<>();
    Map<String, Map<String, Long>> pt = play.playtimes();
    synchronized (this) {
      for (String p : players(pt)) {
        pl.add(nameOf(p));
      }
      out.put("week", week);
      out.put("lastScan", lastScan);
      out.put("public", publicPage);
    }
    pl.sort(String.CASE_INSENSITIVE_ORDER);
    out.put("players", pl);
    return out;
  }

  /** Wer führt in jedem Wert (Netzwerk)? */
  List<Object> highlights(boolean weekly) {
    List<Object> out = new ArrayList<>();
    for (Metric m : Metrics.METRICS) {
      List<Row> r = top(m.id(), null, weekly, 1);
      if (!r.isEmpty()) {
        Map<String, Object> e = new LinkedHashMap<>(m.json());
        e.put("name", r.get(0).name());
        e.put("text", r.get(0).text());
        out.add(e);
      }
    }
    return out;
  }

  /** Bestenliste für die Lobby (wechselt mit jedem Aufruf). */
  public Map<String, Object> board(int i) {
    String id = Metrics.BOARD.get(Math.floorMod(i, Metrics.BOARD.size()));
    boolean weekly = Math.floorMod(i / Metrics.BOARD.size(), 2) == 1;
    Metric m = Metrics.metric(id);
    List<Object> top = new ArrayList<>();
    for (Row r : top(id, null, weekly, 10)) {
      top.add(Map.of("name", r.name(), "seconds", r.value(), "text", r.text()));
    }
    return Map.of("title", m.label() + (weekly ? I18n.tr("gamestats.diese_woche") : I18n.tr("gamestats.im_netzwerk")), "top", top);
  }

  // ================================================================ Web


  public GameStatsWeb web() {
    return web;
  }
}
