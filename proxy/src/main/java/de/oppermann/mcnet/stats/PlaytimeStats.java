package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;

/**
 * Spielzeit pro Spieler und Server, Stoßzeiten (Wochentag × Stunde) und Tageshöchstwerte.
 * Gespeichert in stats.json; laufende Sitzungen werden jede Minute verbucht.
 */
public final class PlaytimeStats {

  public static final class PlayerStat {
    public String name;
    public long total;
    long first;
    long last;
    public int joins;
    public final Map<String, Long> servers = new HashMap<>();
  }

  private record Session(String name, String server, long since) {
  }

  private final Path file;
  private final Logger log;
  private final ZoneId zone;
  private final Map<String, PlayerStat> players = new HashMap<>();
  private final Map<String, Long> servers = new HashMap<>();
  private final long[] heatSum = new long[7 * 24];
  private final long[] heatCount = new long[7 * 24];
  /** Datum → [Höchstwert, Namen]. */
  private final TreeMap<String, Integer> dayPeak = new TreeMap<>();
  private final TreeMap<String, TreeSet<String>> dayPlayers = new TreeMap<>();
  private final Map<UUID, Session> sessions = new HashMap<>();
  private boolean dirty;

  public PlaytimeStats(Path file, Logger log, String timezone) {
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

  private void load() {
    if (file == null || !Files.exists(file)) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
      for (Map.Entry<String, Object> e : Json.obj(root.get("players")).entrySet()) {
        Map<String, Object> m = Json.obj(e.getValue());
        PlayerStat ps = new PlayerStat();
        ps.name = Json.str(m, "name");
        ps.total = num(m.get("total"));
        ps.first = num(m.get("first"));
        ps.last = num(m.get("last"));
        ps.joins = (int) num(m.get("joins"));
        for (Map.Entry<String, Object> s : Json.obj(m.get("servers")).entrySet()) {
          ps.servers.put(s.getKey(), num(s.getValue()));
        }
        if (ps.name != null) {
          players.put(e.getKey(), ps);
        }
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("servers")).entrySet()) {
        servers.put(e.getKey(), num(e.getValue()));
      }
      List<Object> hs = Json.arr(root.get("heatSum"));
      List<Object> hc = Json.arr(root.get("heatCount"));
      for (int i = 0; i < heatSum.length && i < hs.size() && i < hc.size(); i++) {
        heatSum[i] = num(hs.get(i));
        heatCount[i] = num(hc.get(i));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("days")).entrySet()) {
        Map<String, Object> d = Json.obj(e.getValue());
        dayPeak.put(e.getKey(), (int) num(d.get("peak")));
        TreeSet<String> names = new TreeSet<>();
        for (Object o : Json.arr(d.get("players"))) {
          names.add(String.valueOf(o));
        }
        dayPlayers.put(e.getKey(), names);
      }
    } catch (IOException | RuntimeException e) {
      log.warn("stats.json nicht lesbar – Statistik startet neu: " + e.getMessage());
    }
  }

  private static long num(Object o) {
    return o instanceof Number n ? n.longValue() : 0;
  }

  public synchronized void save() {
    if (file == null || !dirty) {
      return;
    }
    Map<String, Object> root = new LinkedHashMap<>();
    Map<String, Object> ps = new LinkedHashMap<>();
    for (Map.Entry<String, PlayerStat> e : players.entrySet()) {
      PlayerStat p = e.getValue();
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", p.name);
      m.put("total", p.total);
      m.put("first", p.first);
      m.put("last", p.last);
      m.put("joins", p.joins);
      m.put("servers", new LinkedHashMap<>(p.servers));
      ps.put(e.getKey(), m);
    }
    root.put("players", ps);
    root.put("servers", new LinkedHashMap<>(servers));
    List<Object> hs = new ArrayList<>();
    List<Object> hc = new ArrayList<>();
    for (int i = 0; i < heatSum.length; i++) {
      hs.add(heatSum[i]);
      hc.add(heatCount[i]);
    }
    root.put("heatSum", hs);
    root.put("heatCount", hc);
    Map<String, Object> days = new LinkedHashMap<>();
    for (String d : dayPeak.keySet()) {
      days.put(d, Map.of("peak", dayPeak.get(d), "players",
          new ArrayList<>(dayPlayers.getOrDefault(d, new TreeSet<>()))));
    }
    root.put("days", days);
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      dirty = false;
    } catch (IOException e) {
      log.warn("stats.json konnte nicht gespeichert werden: " + e.getMessage());
    }
  }

  // ---------------------------------------------------------------- Ereignisse

  private PlayerStat stat(String name) {
    PlayerStat p = players.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> {
      PlayerStat n = new PlayerStat();
      n.first = System.currentTimeMillis();
      return n;
    });
    p.name = name;
    return p;
  }

  /** Spieler ist (neu) auf einem Server – lobby zählt als "lobby". */
  public synchronized void connected(UUID id, String name, String server, long now) {
    Session old = sessions.remove(id);
    if (old != null) {
      book(old, now);
    } else {
      stat(name).joins++;
    }
    sessions.put(id, new Session(name, server, now));
    stat(name).last = now;
    dirty = true;
  }

  public synchronized void disconnected(UUID id, long now) {
    Session old = sessions.remove(id);
    if (old != null) {
      book(old, now);
      stat(old.name()).last = now;
    }
  }

  private void book(Session s, long now) {
    long sec = Math.max(0, (now - s.since()) / 1000);
    if (sec == 0) {
      return;
    }
    PlayerStat p = stat(s.name());
    p.total += sec;
    p.servers.merge(s.server(), sec, Long::sum);
    servers.merge(s.server(), sec, Long::sum);
    dirty = true;
  }

  public synchronized void disconnectAll(long now) {
    for (Session s : sessions.values()) {
      book(s, now);
    }
    sessions.clear();
  }

  /** Jede Minute: laufende Sitzungen verbuchen und Auslastung erfassen. */
  public synchronized void tick(Collection<String> online, long now) {
    for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
      Session s = e.getValue();
      book(s, now);
      e.setValue(new Session(s.name(), s.server(), now));
    }
    ZonedDateTime t = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone);
    int cell = (t.getDayOfWeek().getValue() - 1) * 24 + t.getHour();
    heatSum[cell] += online.size();
    heatCount[cell]++;
    String day = t.toLocalDate().toString();
    dayPeak.merge(day, online.size(), Math::max);
    TreeSet<String> names = dayPlayers.computeIfAbsent(day, k -> new TreeSet<>());
    names.addAll(online);
    String cutoff = LocalDate.now(zone).minusDays(30).toString();
    dayPeak.headMap(cutoff).clear();
    dayPlayers.headMap(cutoff).clear();
    dirty = true;
  }

  // ---------------------------------------------------------------- Abfragen

  private long liveTotal(PlayerStat p, long now) {
    long t = p.total;
    for (Session s : sessions.values()) {
      if (s.name().equalsIgnoreCase(p.name)) {
        t += Math.max(0, (now - s.since()) / 1000);
      }
    }
    return t;
  }

  /** Bestenliste nach Spielzeit (Name, Sekunden). */
  public synchronized List<Map.Entry<String, Long>> top(int n) {
    long now = System.currentTimeMillis();
    List<Map.Entry<String, Long>> l = new ArrayList<>();
    for (PlayerStat p : players.values()) {
      l.add(Map.entry(p.name, liveTotal(p, now)));
    }
    l.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
    return l.subList(0, Math.min(n, l.size()));
  }

  public synchronized PlayerStat player(String name) {
    PlayerStat p = players.get(name.toLowerCase(Locale.ROOT));
    if (p == null) {
      return null;
    }
    PlayerStat copy = new PlayerStat();
    copy.name = p.name;
    copy.total = liveTotal(p, System.currentTimeMillis());
    copy.first = p.first;
    copy.last = p.last;
    copy.joins = p.joins;
    copy.servers.putAll(p.servers);
    return copy;
  }

  /** Spielzeit je Spieler (klein geschrieben) und Server in Sekunden, laufende Sitzungen eingerechnet. */
  synchronized Map<String, Map<String, Long>> playtimes() {
    long now = System.currentTimeMillis();
    Map<String, Map<String, Long>> out = new HashMap<>();
    for (Map.Entry<String, PlayerStat> e : players.entrySet()) {
      out.put(e.getKey(), new HashMap<>(e.getValue().servers));
    }
    for (Session s : sessions.values()) {
      long sec = Math.max(0, (now - s.since()) / 1000);
      if (sec > 0) {
        out.computeIfAbsent(s.name().toLowerCase(Locale.ROOT), k -> new HashMap<>()).merge(s.server(), sec, Long::sum);
      }
    }
    return out;
  }

  /** Name in richtiger Schreibweise, null wenn unbekannt. */
  synchronized String displayName(String lower) {
    PlayerStat p = players.get(lower);
    return p == null ? null : p.name;
  }

  /** Zuerst gesehen (ms), 0 wenn unbekannt. */
  synchronized long firstSeen(String lower) {
    PlayerStat p = players.get(lower);
    return p == null ? 0 : p.first;
  }

  /** Alles fürs Dashboard. */
  public synchronized Map<String, Object> summary() {
    long now = System.currentTimeMillis();
    Map<String, Object> m = new LinkedHashMap<>();
    List<Object> top = new ArrayList<>();
    for (Map.Entry<String, Long> e : top(25)) {
      PlayerStat p = players.get(e.getKey().toLowerCase(Locale.ROOT));
      String fav = p.servers.entrySet().stream().filter(x -> !x.getKey().equals("lobby"))
          .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
      top.add(Map.of("name", e.getKey(), "seconds", e.getValue(), "last", p.last, "joins", p.joins, "favorite", fav));
    }
    m.put("players", top);
    List<Object> srv = new ArrayList<>();
    servers.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(15)
        .forEach(e -> srv.add(Map.of("name", e.getKey(), "seconds", e.getValue())));
    m.put("servers", srv);
    List<Object> heat = new ArrayList<>();
    for (int i = 0; i < heatSum.length; i++) {
      heat.add(heatCount[i] == 0 ? 0.0 : Math.round(10.0 * heatSum[i] / heatCount[i]) / 10.0);
    }
    m.put("heat", heat);
    List<Object> days = new ArrayList<>();
    for (String d : dayPeak.keySet()) {
      days.add(Map.of("day", d, "peak", dayPeak.get(d), "players", dayPlayers.getOrDefault(d, new TreeSet<>()).size()));
    }
    m.put("days", days);
    long totalSec = 0;
    for (PlayerStat p : players.values()) {
      totalSec += liveTotal(p, now);
    }
    m.put("totalPlayers", players.size());
    m.put("totalSeconds", totalSec);
    String today = LocalDate.now(zone).toString();
    m.put("today", dayPlayers.getOrDefault(today, new TreeSet<>()).size());
    return m;
  }

  /** "12 h 30 min" */
  public static String duration(long sec) {
    long h = sec / 3600;
    long min = (sec % 3600) / 60;
    if (h == 0) {
      return min + " min";
    }
    return h + " h" + (min == 0 ? "" : " " + min + " min");
  }
}
