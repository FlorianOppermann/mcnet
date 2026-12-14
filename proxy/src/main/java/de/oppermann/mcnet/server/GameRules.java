package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.GameRuleTable;
import de.oppermann.mcnet.common.GameRuleTable.Rule;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spielregeln, Schwierigkeit, Zeit und Wetter eines laufenden Servers – über RCON, damit es auf jeder
 * Plattform geht (Paper, Fabric/Vanilla, Forge, eigene Jars).
 *
 * <p>Seit Minecraft 1.21.11 heißen die Spielregeln anders ({@code keepInventory} → {@code keep_inventory},
 * {@code doDaylightCycle} → {@code advance_time} …), einige sind umgedreht ({@code disableRaids} →
 * {@code raids}). Welche Generation ein Server spricht, wird beim ersten Zugriff ausprobiert und gemerkt.
 */
public final class GameRules {

  public static final List<Rule> RULES = GameRuleTable.RULES;
  public static final List<String> DIFFICULTIES = GameRuleTable.DIFFICULTIES;
  public static final List<String> TIMES = GameRuleTable.TIMES;
  public static final List<String> WEATHER = GameRuleTable.WEATHER;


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
      String v = !gen && r.invertedLegacy() ? String.valueOf(!Boolean.parseBoolean(raw)) : raw;
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", r.id());
      m.put("label", r.label());
      m.put("type", r.number() ? "number" : "flag");
      m.put("value", v);
      m.put("default", r.fallback());
      if (r.number()) {
        m.put("max", r.max());
      }
      rules.add(m);
    }
    res.put("rules", rules);
    return res;
  }

  /** Eine Regel setzen; liefert den neuen Wert (so, wie das Menü ihn zeigt). */
  public String set(ManagedServer s, String ruleId, String value) throws IOException {
    requireRunning(s);
    Rule r = GameRuleTable.rule(ruleId);
    if (r == null) {
      throw new UserException(I18n.tr("gamerules.unknown", "rule", String.valueOf(ruleId)));
    }
    String v = normalize(r, value);
    boolean gen = generation(s);
    String name = r.name(gen);
    if (name == null) {
      throw new UserException(I18n.tr("gamerules.not_on_version", "rule", r.label()));
    }
    String sent = !gen && r.invertedLegacy() ? String.valueOf(!Boolean.parseBoolean(v)) : v;
    check(rcon.run(s, List.of("gamerule " + name + " " + sent)));
    return v;
  }

  /** Wert prüfen: an/aus bzw. Zahl im erlaubten Bereich. */
  static String normalize(Rule r, String value) {
    String v = r.normalize(value);
    if (v == null) {
      throw new UserException(r.number() ? I18n.tr("gamerules.number_range", "rule", r.label(), "max", r.max())
          : I18n.tr("gamerules.on_or_off", "rule", r.label()));
    }
    return v;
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
    return GameRuleTable.parseValue(response);
  }

  static String parseDifficulty(String response) {
    return GameRuleTable.parseDifficulty(response);
  }

  /** Fehlermeldungen des Servers ("Unknown or incomplete command", "Incorrect argument") weiterreichen. */
  private static void check(List<String> out) {
    for (String o : out) {
      if (GameRuleTable.isError(o)) {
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
