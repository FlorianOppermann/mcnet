package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spielregeln, Schwierigkeit, Zeit und Wetter eines laufenden Servers – über RCON, damit es auf jeder
 * Plattform geht (Paper, Fabric/Vanilla, Forge, eigene Jars).
 *
 * <p>Seit Minecraft 1.21.11 heißen die Spielregeln anders ({@code keepInventory} → {@code keep_inventory},
 * {@code doDaylightCycle} → {@code advance_time} …), einige sind umgedreht ({@code disableRaids} →
 * {@code raids}). Welche Generation ein Server spricht, wird beim ersten Zugriff ausprobiert und gemerkt.
 */
public final class GameRules {

  /**
   * Eine Spielregel. id = Schlüssel (für Texte und API), modern = Name ab 1.21.11, legacy = Name davor
   * (null = gibt es in der Generation nicht).
   */
  public record Rule(String id, String modern, String legacy, boolean number, String fallback, boolean invertedLegacy,
      int max) {
    static Rule flag(String id, String legacy, boolean def) {
      return new Rule(id, id, legacy, false, String.valueOf(def), false, 0);
    }

    static Rule num(String id, String legacy, int def, int max) {
      return new Rule(id, id, legacy, true, String.valueOf(def), false, max);
    }

    /** Name in der Generation des Servers (null = gibt es dort nicht). */
    String name(boolean isModern) {
      return isModern ? modern : legacy;
    }

    public String label() {
      return I18n.tr("gamerules." + id);
    }
  }

  /** Was das Menü zeigt – die gängigsten Regeln, in sinnvoller Reihenfolge. */
  public static final List<Rule> RULES = List.of(
      Rule.num("players_sleeping_percentage", "playersSleepingPercentage", 100, 100),
      Rule.num("random_tick_speed", "randomTickSpeed", 3, 1000),
      Rule.flag("advance_time", "doDaylightCycle", true),
      Rule.flag("advance_weather", "doWeatherCycle", true),
      Rule.flag("keep_inventory", "keepInventory", false),
      Rule.flag("mob_griefing", "mobGriefing", true),
      Rule.flag("pvp", null, true),
      Rule.flag("spawn_mobs", "doMobSpawning", true),
      Rule.flag("spawn_phantoms", "doInsomnia", true),
      Rule.flag("spawn_patrols", "doPatrolSpawning", true),
      Rule.flag("spawn_wandering_traders", "doTraderSpawning", true),
      new Rule("raids", "raids", "disableRaids", false, "true", true, 0),
      Rule.num("fire_spread_radius_around_player", null, 128, 1000),
      new Rule("fire_tick", null, "doFireTick", false, "true", false, 0), // ab 1.21.11: Radius oben
      Rule.flag("natural_health_regeneration", "naturalRegeneration", true),
      Rule.flag("immediate_respawn", "doImmediateRespawn", false),
      Rule.flag("fall_damage", "fallDamage", true),
      Rule.flag("mob_drops", "doMobLoot", true),
      Rule.flag("block_drops", "doTileDrops", true),
      Rule.flag("show_death_messages", "showDeathMessages", true),
      Rule.flag("show_advancement_messages", "announceAdvancements", true),
      Rule.num("respawn_radius", "spawnRadius", 10, 1000),
      Rule.num("max_entity_cramming", "maxEntityCramming", 24, 1000));

  public static final List<String> DIFFICULTIES = List.of("peaceful", "easy", "normal", "hard");
  public static final List<String> TIMES = List.of("day", "noon", "night", "midnight");
  public static final List<String> WEATHER = List.of("clear", "rain", "thunder");

  private static final Pattern VALUE = Pattern.compile("(?:set to|is currently)[^:]*:\\s*(\\S+)\\s*$");
  private static final Pattern DIFFICULTY = Pattern.compile("(?i)\\b(peaceful|easy|normal|hard)\\b");

  /** Führt RCON-Befehle aus (für Tests ersetzbar). */
  public interface Rcon {
    List<String> run(ManagedServer s, List<String> commands) throws IOException;
  }

  private final Rcon rcon;
  /** Servername → true (neue Namen) / false (alte Namen). */
  private final Map<String, Boolean> modern = new ConcurrentHashMap<>();

  public GameRules(Rcon rcon) {
    this.rcon = rcon;
  }

  public static Rule rule(String id) {
    String key = id == null ? "" : id.toLowerCase(Locale.ROOT).replace("minecraft:", "");
    for (Rule r : RULES) {
      if (r.id.equals(key) || (r.legacy != null && r.legacy.equalsIgnoreCase(key))) {
        return r;
      }
    }
    return null;
  }

  /** Aktueller Stand: Schwierigkeit und alle Regeln, die der Server kennt (Wert als Text). */
  public Map<String, Object> read(ManagedServer s) throws IOException {
    requireRunning(s);
    boolean gen = generation(s);
    List<Rule> known = new ArrayList<>();
    List<String> cmds = new ArrayList<>();
    cmds.add("difficulty");
    for (Rule r : RULES) {
      String n = r.name(gen);
      if (n != null) {
        known.add(r);
        cmds.add("gamerule " + n);
      }
    }
    List<String> out = rcon.run(s, cmds);
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("difficulty", parseDifficulty(out.isEmpty() ? "" : out.get(0)));
    List<Object> rules = new ArrayList<>();
    for (int i = 0; i < known.size(); i++) {
      Rule r = known.get(i);
      String raw = i + 1 < out.size() ? parseValue(out.get(i + 1)) : null;
      if (raw == null) {
        continue; // gibt es auf dieser Version nicht
      }
      String v = !gen && r.invertedLegacy ? String.valueOf(!Boolean.parseBoolean(raw)) : raw;
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", r.id);
      m.put("label", r.label());
      m.put("type", r.number ? "number" : "flag");
      m.put("value", v);
      m.put("default", r.fallback);
      if (r.number) {
        m.put("max", r.max);
      }
      rules.add(m);
    }
    res.put("rules", rules);
    return res;
  }

  /** Eine Regel setzen; liefert den neuen Wert (so, wie das Menü ihn zeigt). */
  public String set(ManagedServer s, String ruleId, String value) throws IOException {
    requireRunning(s);
    Rule r = rule(ruleId);
    if (r == null) {
      throw new UserException(I18n.tr("gamerules.unknown", "rule", String.valueOf(ruleId)));
    }
    String v = normalize(r, value);
    boolean gen = generation(s);
    String name = r.name(gen);
    if (name == null) {
      throw new UserException(I18n.tr("gamerules.not_on_version", "rule", r.label()));
    }
    String sent = !gen && r.invertedLegacy ? String.valueOf(!Boolean.parseBoolean(v)) : v;
    check(rcon.run(s, List.of("gamerule " + name + " " + sent)));
    return v;
  }

  /** Wert prüfen: an/aus bzw. Zahl im erlaubten Bereich. */
  static String normalize(Rule r, String value) {
    String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    if (r.number) {
      try {
        int n = Integer.parseInt(v);
        if (n < 0 || n > r.max) {
          throw new NumberFormatException();
        }
        return String.valueOf(n);
      } catch (NumberFormatException e) {
        throw new UserException(I18n.tr("gamerules.number_range", "rule", r.label(), "max", r.max));
      }
    }
    return switch (v) {
      case "true", "on", "an", "1", "ja", "yes" -> "true";
      case "false", "off", "aus", "0", "nein", "no" -> "false";
      default -> throw new UserException(I18n.tr("gamerules.on_or_off", "rule", r.label()));
    };
  }

  public void difficulty(ManagedServer s, String d) throws IOException {
    requireRunning(s);
    String v = d == null ? "" : d.toLowerCase(Locale.ROOT);
    if (!DIFFICULTIES.contains(v)) {
      throw new UserException(I18n.tr("gamerules.bad_difficulty", "values", String.join(", ", DIFFICULTIES)));
    }
    check(rcon.run(s, List.of("difficulty " + v)));
  }

  public void time(ManagedServer s, String t) throws IOException {
    requireRunning(s);
    String v = t == null ? "" : t.toLowerCase(Locale.ROOT);
    if (!TIMES.contains(v)) {
      throw new UserException(I18n.tr("gamerules.bad_time", "values", String.join(", ", TIMES)));
    }
    check(rcon.run(s, List.of("time set " + v)));
  }

  public void weather(ManagedServer s, String w) throws IOException {
    requireRunning(s);
    String v = w == null ? "" : w.toLowerCase(Locale.ROOT);
    if (!WEATHER.contains(v)) {
      throw new UserException(I18n.tr("gamerules.bad_weather", "values", String.join(", ", WEATHER)));
    }
    check(rcon.run(s, List.of("weather " + v)));
  }

  /** Neue (1.21.11+) oder alte Namen? Einmal ausprobieren, dann merken. */
  boolean generation(ManagedServer s) throws IOException {
    String key = s.name + "|" + s.version;
    Boolean g = modern.get(key);
    if (g == null) {
      List<String> out = rcon.run(s, List.of("gamerule random_tick_speed"));
      g = !out.isEmpty() && parseValue(out.get(0)) != null;
      modern.put(key, g);
    }
    return g;
  }

  /** Nach einem Update oder Typwechsel neu ausprobieren. */
  public void forget(String server) {
    modern.keySet().removeIf(k -> k.startsWith(server + "|"));
  }

  static String parseValue(String response) {
    if (response == null) {
      return null;
    }
    Matcher m = VALUE.matcher(response.strip());
    return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
  }

  static String parseDifficulty(String response) {
    Matcher m = DIFFICULTY.matcher(response == null ? "" : response);
    return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
  }

  /** Fehlermeldungen des Servers ("Unknown or incomplete command", "Incorrect argument") weiterreichen. */
  private static void check(List<String> out) {
    for (String o : out) {
      String l = o.toLowerCase(Locale.ROOT);
      if (l.contains("unknown") || l.contains("incorrect") || l.contains("invalid") || l.contains("expected")) {
        throw new UserException(I18n.tr("gamerules.server_said", "text", o.strip()));
      }
    }
  }

  private static void requireRunning(ManagedServer s) {
    if (!s.running) {
      throw new UserException(I18n.tr("gamerules.not_running", "name", s.name));
    }
  }
}
