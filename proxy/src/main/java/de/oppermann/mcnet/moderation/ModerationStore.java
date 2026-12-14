package de.oppermann.mcnet.moderation;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * Netzwerkweite Moderation: Strafen (Bann, Stummschaltung, Kick, Verwarnung),
 * Reports von Spielern und die Moderator-Rolle. Liegt in moderation.json.
 */
public final class ModerationStore {

  public static final String BAN = "ban";
  public static final String MUTE = "mute";
  public static final String KICK = "kick";
  public static final String WARN = "warn";

  /** Eine Strafe. until = 0 heißt dauerhaft (nur bei Bann/Mute relevant). */
  public static final class Punishment {
    public int id;
    public String type;
    public String uuid;
    public String name;
    public String reason;
    public String by;
    public long at;
    public long until;
    public String server;
    public String liftedBy;
    public long liftedAt;
    /** Verwarnungen: hat der Spieler sie schon gesehen? */
    boolean notified;

    public boolean isActive(long now) {
      return (BAN.equals(type) || MUTE.equals(type)) && liftedAt == 0 && (until == 0 || until > now);
    }

    public boolean permanent() {
      return until == 0;
    }

    Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("type", type);
      if (uuid != null) {
        m.put("uuid", uuid);
      }
      m.put("name", name);
      m.put("reason", reason);
      m.put("by", by);
      m.put("at", at);
      m.put("until", until);
      if (server != null) {
        m.put("server", server);
      }
      if (liftedAt != 0) {
        m.put("liftedBy", liftedBy);
        m.put("liftedAt", liftedAt);
      }
      if (notified) {
        m.put("notified", true);
      }
      return m;
    }

    static Punishment fromJson(Map<String, Object> m) {
      Punishment p = new Punishment();
      p.id = (int) num(m.get("id"));
      p.type = Json.str(m, "type");
      p.uuid = Json.str(m, "uuid");
      p.name = Json.str(m, "name");
      p.reason = Json.str(m, "reason");
      p.by = Json.str(m, "by");
      p.at = num(m.get("at"));
      p.until = num(m.get("until"));
      p.server = Json.str(m, "server");
      p.liftedBy = Json.str(m, "liftedBy");
      p.liftedAt = num(m.get("liftedAt"));
      p.notified = Boolean.TRUE.equals(m.get("notified"));
      return p;
    }
  }

  /** Meldung eines Spielers über einen anderen. */
  public static final class Report {
    public int id;
    String reporter;
    String target;
    String server;
    String reason;
    public long at;
    String closedBy;
    long closedAt;
    public String note;

    public boolean open() {
      return closedAt == 0;
    }

    public Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("reporter", reporter);
      m.put("target", target);
      if (server != null) {
        m.put("server", server);
      }
      m.put("reason", reason);
      m.put("at", at);
      if (closedAt != 0) {
        m.put("closedBy", closedBy);
        m.put("closedAt", closedAt);
        if (note != null) {
          m.put("note", note);
        }
      }
      return m;
    }

    static Report fromJson(Map<String, Object> m) {
      Report r = new Report();
      r.id = (int) num(m.get("id"));
      r.reporter = Json.str(m, "reporter");
      r.target = Json.str(m, "target");
      r.server = Json.str(m, "server");
      r.reason = Json.str(m, "reason");
      r.at = num(m.get("at"));
      r.closedBy = Json.str(m, "closedBy");
      r.closedAt = num(m.get("closedAt"));
      r.note = Json.str(m, "note");
      return r;
    }
  }

  private static final int MAX_REPORTS = 500;

  private final Path file;
  private final Logger log;
  private final List<Punishment> punishments = new ArrayList<>();
  private final List<Report> reports = new ArrayList<>();
  /** Moderatoren: klein → Anzeigename. */
  private final Map<String, String> mods = new LinkedHashMap<>();
  /** Zuletzt gesehene UUID pro Name (klein → [Name, UUID]). */
  private final Map<String, String[]> seen = new LinkedHashMap<>();
  private int nextId = 1;
  private int nextReport = 1;

  private static final Pattern DURATION = Pattern.compile(
      "(?i)(\\d{1,5})\\s*(s|sek|m|min|h|std|d|t|tag|tage|w|wo|mo)");

  public ModerationStore(Path file, Logger log) {
    this.file = file;
    this.log = log;
    load();
  }

  private static long num(Object o) {
    return o instanceof Number n ? n.longValue() : 0;
  }

  private static String key(String name) {
    return name == null ? "" : name.toLowerCase(Locale.ROOT);
  }

  // ---------------------------------------------------------------- Speichern

  private void load() {
    if (file == null || !Files.exists(file)) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
      for (Object o : Json.arr(root.get("punishments"))) {
        punishments.add(Punishment.fromJson(Json.obj(o)));
      }
      for (Object o : Json.arr(root.get("reports"))) {
        reports.add(Report.fromJson(Json.obj(o)));
      }
      for (Object o : Json.arr(root.get("mods"))) {
        mods.put(key(String.valueOf(o)), String.valueOf(o));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("seen")).entrySet()) {
        List<Object> v = Json.arr(e.getValue());
        if (v.size() == 2) {
          seen.put(e.getKey(), new String[] {String.valueOf(v.get(0)), String.valueOf(v.get(1))});
        }
      }
      nextId = (int) Math.max(1, num(root.get("nextId")));
      nextReport = (int) Math.max(1, num(root.get("nextReport")));
    } catch (IOException | RuntimeException e) {
      log.error("moderation.json konnte nicht gelesen werden", e);
    }
  }

  private void save() {
    if (file == null) {
      return;
    }
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("nextId", nextId);
    root.put("nextReport", nextReport);
    root.put("mods", new ArrayList<>(mods.values()));
    List<Object> ps = new ArrayList<>();
    for (Punishment p : punishments) {
      ps.add(p.toJson());
    }
    root.put("punishments", ps);
    List<Object> rs = new ArrayList<>();
    for (Report r : reports) {
      rs.add(r.toJson());
    }
    root.put("reports", rs);
    Map<String, Object> sn = new LinkedHashMap<>();
    for (Map.Entry<String, String[]> e : seen.entrySet()) {
      sn.put(e.getKey(), List.of(e.getValue()[0], e.getValue()[1]));
    }
    root.put("seen", sn);
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      log.error("moderation.json konnte nicht gespeichert werden", e);
    }
  }

  // ---------------------------------------------------------------- Spieler wiedererkennen

  /** Beim Login: Name ↔ UUID merken, offene Strafen ohne UUID an die UUID binden. */
  synchronized void seen(UUID uuid, String name) {
    String id = uuid.toString();
    boolean changed = false;
    String[] old = seen.get(key(name));
    if (old == null || !old[0].equals(name) || !old[1].equals(id)) {
      // alter Name derselben UUID wird ersetzt (Namensänderung)
      seen.values().removeIf(v -> v[1].equals(id));
      seen.put(key(name), new String[] {name, id});
      changed = true;
    }
    for (Punishment p : punishments) {
      if (p.uuid == null && p.name != null && p.name.equalsIgnoreCase(name) && p.liftedAt == 0) {
        p.uuid = id;
        changed = true;
      }
    }
    if (changed) {
      save();
    }
  }

  public synchronized String uuidOf(String name) {
    String[] v = seen.get(key(name));
    return v == null ? null : v[1];
  }

  /** Richtig geschriebener Name, falls der Spieler schon einmal da war. */
  public synchronized String displayName(String name) {
    String[] v = seen.get(key(name));
    return v == null ? name : v[0];
  }

  private boolean matches(Punishment p, String uuid, String name) {
    if (p.uuid != null && uuid != null) {
      return p.uuid.equals(uuid);
    }
    return p.name != null && name != null && p.name.equalsIgnoreCase(name);
  }

  // ---------------------------------------------------------------- Strafen

  public synchronized Punishment active(String type, UUID uuid, String name, long now) {
    String id = uuid == null ? uuidOf(name) : uuid.toString();
    for (Punishment p : punishments) {
      if (type.equals(p.type) && p.isActive(now) && matches(p, id, name)) {
        return p;
      }
    }
    return null;
  }

  /**
   * Neue Strafe. durationMs: 0 = dauerhaft (Bann/Mute), bei Kick/Warn egal.
   * Ein bestehender Bann/Mute desselben Spielers wird dabei ersetzt.
   */
  public synchronized Punishment add(String type, String name, UUID uuid, String reason, String by, long now,
      long durationMs, String server) {
    Punishment p = new Punishment();
    p.id = nextId++;
    p.type = type;
    p.name = displayName(name);
    p.uuid = uuid != null ? uuid.toString() : uuidOf(name);
    p.reason = reason == null || reason.isBlank() ? null : reason.strip();
    p.by = by;
    p.at = now;
    p.server = server;
    if (BAN.equals(type) || MUTE.equals(type)) {
      p.until = durationMs <= 0 ? 0 : now + durationMs;
      for (Punishment old : punishments) {
        if (type.equals(old.type) && old.isActive(now) && matches(old, p.uuid, p.name)) {
          old.liftedAt = now;
          old.liftedBy = by + " (ersetzt)";
        }
      }
    } else {
      p.until = now;
    }
    punishments.add(p);
    save();
    return p;
  }

  /** Hebt einen aktiven Bann/Mute auf (oder null, wenn keiner aktiv ist). */
  synchronized Punishment lift(String type, String name, String by, long now) {
    String id = uuidOf(name);
    Punishment hit = null;
    for (Punishment p : punishments) {
      if (type.equals(p.type) && p.isActive(now) && matches(p, id, name)) {
        p.liftedAt = now;
        p.liftedBy = by;
        hit = p;
      }
    }
    if (hit != null) {
      save();
    }
    return hit;
  }

  /** Verlauf eines Spielers, neueste zuerst. */
  public synchronized List<Punishment> history(String name) {
    String id = uuidOf(name);
    List<Punishment> out = new ArrayList<>();
    for (int i = punishments.size() - 1; i >= 0; i--) {
      Punishment p = punishments.get(i);
      if (matches(p, id, name) || (p.name != null && p.name.equalsIgnoreCase(name))) {
        out.add(p);
      }
    }
    return out;
  }

  /** Alle aktiven Banns und Mutes, neueste zuerst. */
  public synchronized List<Punishment> activeAll(long now) {
    List<Punishment> out = new ArrayList<>();
    for (int i = punishments.size() - 1; i >= 0; i--) {
      if (punishments.get(i).isActive(now)) {
        out.add(punishments.get(i));
      }
    }
    return out;
  }

  /** Die letzten n Einträge (für das Dashboard), neueste zuerst. */
  public synchronized List<Punishment> recent(int n) {
    List<Punishment> out = new ArrayList<>();
    for (int i = punishments.size() - 1; i >= 0 && out.size() < n; i--) {
      out.add(punishments.get(i));
    }
    return out;
  }

  /** Ungesehene Verwarnungen (beim nächsten Login zeigen) – markiert sie als gesehen. */
  synchronized List<Punishment> takeUnseenWarnings(UUID uuid, String name) {
    List<Punishment> out = new ArrayList<>();
    for (Punishment p : punishments) {
      if (WARN.equals(p.type) && !p.notified && matches(p, uuid.toString(), name)) {
        p.notified = true;
        out.add(p);
      }
    }
    if (!out.isEmpty()) {
      save();
    }
    return out;
  }

  synchronized void markNotified(Punishment p) {
    p.notified = true;
    save();
  }

  // ---------------------------------------------------------------- Reports

  public synchronized Report addReport(String reporter, String target, String server, String reason, long now) {
    Report r = new Report();
    r.id = nextReport++;
    r.reporter = reporter;
    r.target = displayName(target);
    r.server = server;
    r.reason = reason;
    r.at = now;
    reports.add(r);
    while (reports.size() > MAX_REPORTS) {
      // älteste erledigte zuerst wegwerfen
      int idx = -1;
      for (int i = 0; i < reports.size(); i++) {
        if (!reports.get(i).open()) {
          idx = i;
          break;
        }
      }
      reports.remove(idx >= 0 ? idx : 0);
    }
    save();
    return r;
  }

  public synchronized List<Report> openReports() {
    List<Report> out = new ArrayList<>();
    for (int i = reports.size() - 1; i >= 0; i--) {
      if (reports.get(i).open()) {
        out.add(reports.get(i));
      }
    }
    return out;
  }

  public synchronized List<Report> recentReports(int n) {
    List<Report> out = new ArrayList<>();
    for (int i = reports.size() - 1; i >= 0 && out.size() < n; i--) {
      out.add(reports.get(i));
    }
    return out;
  }

  public synchronized Report report(int id) {
    for (Report r : reports) {
      if (r.id == id) {
        return r;
      }
    }
    return null;
  }

  public synchronized Report closeReport(int id, String by, String note, long now) {
    Report r = report(id);
    if (r == null || !r.open()) {
      return null;
    }
    r.closedAt = now;
    r.closedBy = by;
    r.note = note == null || note.isBlank() ? null : note.strip();
    save();
    return r;
  }

  /** Letzter Report dieses Spielers (für die Abklingzeit). */
  synchronized long lastReportBy(String reporter) {
    long last = 0;
    for (Report r : reports) {
      if (r.reporter != null && r.reporter.equalsIgnoreCase(reporter)) {
        last = Math.max(last, r.at);
      }
    }
    return last;
  }

  // ---------------------------------------------------------------- Moderatoren

  public synchronized boolean isMod(String name) {
    return name != null && mods.containsKey(key(name));
  }

  public synchronized boolean addMod(String name) {
    boolean added = mods.putIfAbsent(key(name), name) == null;
    if (added) {
      save();
    }
    return added;
  }

  synchronized boolean removeMod(String name) {
    boolean had = mods.remove(key(name)) != null;
    if (had) {
      save();
    }
    return had;
  }

  public synchronized List<String> mods() {
    return new ArrayList<>(mods.values());
  }

  // ---------------------------------------------------------------- Zeit

  /**
   * "30m", "2h", "3d", "1w", "1mo" → Millisekunden; "perm"/"dauerhaft"/"permanent" → 0;
   * alles andere → -1 (keine Dauer, gehört zum Grund).
   */
  public static long parseDuration(String s) {
    if (s == null) {
      return -1;
    }
    String t = s.toLowerCase(Locale.ROOT);
    if (t.equals("perm") || t.equals("permanent") || t.equals("dauerhaft") || t.equals("forever")) {
      return 0;
    }
    Matcher m = DURATION.matcher(t);
    if (!m.matches()) {
      return -1;
    }
    long n = Long.parseLong(m.group(1));
    if (n <= 0) {
      return -1;
    }
    long unit = switch (m.group(2).toLowerCase(Locale.ROOT)) {
      case "s", "sek" -> 1000L;
      case "m", "min" -> 60_000L;
      case "h", "std" -> 3_600_000L;
      case "d", "t", "tag", "tage" -> 86_400_000L;
      case "w", "wo" -> 7 * 86_400_000L;
      default -> 30 * 86_400_000L; // mo
    };
    return Math.min(n * unit, 3650L * 86_400_000L);
  }

  /** "3 Tage", "2 Std.", "45 Min." – grob, für Menschen. */
  public static String formatDuration(long ms) {
    long min = Math.max(1, Math.round(ms / 60_000.0));
    if (min < 60) {
      return I18n.tr("moderationstore.min", "min", min);
    }
    long h = Math.round(min / 60.0);
    if (h < 24 || (h < 48 && h % 24 != 0)) {
      return h + " Std.";
    }
    long d = Math.round(h / 24.0);
    return d + (d == 1 ? I18n.tr("moderationstore.tag") : I18n.tr("moderationstore.tage"));
  }

  /** "dauerhaft" oder "noch 2 Std.". */
  public static String remaining(Punishment p, long now) {
    return p.permanent() ? I18n.tr("common.permanent") : I18n.tr("moderationstore.noch", "formatDuration", formatDuration(p.until - now));
  }

  public static String typeLabel(String type) {
    return switch (type) {
      case BAN -> "Bann";
      case MUTE -> "Stummschaltung";
      case KICK -> "Kick";
      case WARN -> "Verwarnung";
      default -> type;
    };
  }
}
