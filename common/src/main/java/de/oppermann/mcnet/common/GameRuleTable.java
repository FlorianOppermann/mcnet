package de.oppermann.mcnet.common;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Die Spielregeln, die mcnet anbietet – mit Namen vor und ab Minecraft 1.21.11 ({@code keepInventory} →
 * {@code keep_inventory}, {@code disableRaids} → {@code raids} …). Genutzt vom Proxy (RCON) und vom
 * Admin-Plugin (Konsolenbefehle), damit beide dieselbe Liste zeigen.
 */
public final class GameRuleTable {

  private GameRuleTable() {
  }

  /**
   * Eine Spielregel. id = Schlüssel (für Texte und API), modern = Name ab 1.21.11, legacy = Name davor
   * (null = gibt es in der Generation nicht).
   */
  public record Rule(String id, String modern, String legacy, boolean number, String fallback, boolean invertedLegacy,
      int max) {
    public static Rule flag(String id, String legacy, boolean def) {
      return new Rule(id, id, legacy, false, String.valueOf(def), false, 0);
    }

    public static Rule num(String id, String legacy, int def, int max) {
      return new Rule(id, id, legacy, true, String.valueOf(def), false, max);
    }

    /** Name in der Generation des Servers (null = gibt es dort nicht). */
    public String name(boolean isModern) {
      return isModern ? modern : legacy;
    }

    public String label() {
      return I18n.tr("gamerules." + id);
    }

    /**
     * Wert prüfen: an/aus bzw. Zahl im erlaubten Bereich. Liefert den Wert als "true"/"false"/Zahl oder
     * null, wenn er nicht passt.
     */
    public String normalize(String value) {
      String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
      if (number) {
        try {
          int n = Integer.parseInt(v);
          return n < 0 || n > max ? null : String.valueOf(n);
        } catch (NumberFormatException e) {
          return null;
        }
      }
      return switch (v) {
        case "true", "on", "an", "1", "ja", "yes" -> "true";
        case "false", "off", "aus", "0", "nein", "no" -> "false";
        default -> null;
      };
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

  public static Rule rule(String id) {
    String key = id == null ? "" : id.toLowerCase(Locale.ROOT).replace("minecraft:", "");
    for (Rule r : RULES) {
      if (r.id().equals(key) || (r.legacy() != null && r.legacy().equalsIgnoreCase(key))) {
        return r;
      }
    }
    return null;
  }

  /** Wert aus der Antwort auf "gamerule &lt;name&gt;" (null = Regel unbekannt). */
  public static String parseValue(String response) {
    if (response == null) {
      return null;
    }
    Matcher m = VALUE.matcher(response.strip());
    return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
  }

  /** Schwierigkeit aus der Antwort auf "difficulty". */
  public static String parseDifficulty(String response) {
    Matcher m = DIFFICULTY.matcher(response == null ? "" : response);
    return m.find() ? m.group(1).toLowerCase(Locale.ROOT) : null;
  }

  /** Fehlermeldung eines Servers auf einen Befehl? */
  public static boolean isError(String response) {
    String l = response == null ? "" : response.toLowerCase(Locale.ROOT);
    return l.contains("unknown") || l.contains("incorrect") || l.contains("invalid") || l.contains("expected");
  }
}
