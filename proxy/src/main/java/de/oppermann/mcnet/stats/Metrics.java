package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.util.UserException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Die Werte der Spielerstatistik: Liste, deutsche Kurzwörter für Befehle, Anzeige-Format. */
public final class Metrics {

  static final String PLAYTIME = "playtime";

  static final List<Metric> METRICS = List.of(
      new Metric(PLAYTIME, "Spielzeit", "time"),
      new Metric("mob_kills", "Mob-Kills", "n"),
      new Metric("player_kills", "Spieler-Kills", "n"),
      new Metric("deaths", "Tode", "n"),
      new Metric("mined", "Abgebaute Blöcke", "n"),
      new Metric("ores", "Erze abgebaut", "n"),
      new Metric("placed", "Platzierte Blöcke", "n"),
      new Metric("distance", "Strecke gesamt", "cm"),
      new Metric("walk", "zu Fuß", "cm"),
      new Metric("swim", "geschwommen", "cm"),
      new Metric("elytra", "mit Elytra", "cm"),
      new Metric("boat", "mit dem Boot", "cm"),
      new Metric("ride", "geritten & gefahren", "cm"),
      new Metric("advancements", "Fortschritte", "n"));

  /** Wechseln sich auf der Bestenliste in der Lobby ab. */
  public static final List<String> BOARD = List.of(PLAYTIME, "mob_kills", "mined", "distance", "advancements", "deaths",
      "placed");

  /** Deutsche Kurzwörter für Befehle → Wert. */
  static final Map<String, String> ALIAS_MAP = aliasMap();

  public static final List<String> ALIASES = List.of("spielzeit", "kills", "pvp", "tode", "abgebaut", "erze", "platziert",
      "strecke", "fuss", "schwimmen", "elytra", "boot", "reiten", "fortschritte");

  private Metrics() {
  }

  private static Map<String, String> aliasMap() {
    Map<String, String> m = new HashMap<>();
    String[] ids = {PLAYTIME, "mob_kills", "player_kills", "deaths", "mined", "ores", "placed", "distance", "walk",
        "swim", "elytra", "boat", "ride", "advancements"};
    String[] de = {"spielzeit", "kills", "pvp", "tode", "abgebaut", "erze", "platziert", "strecke", "fuss",
        "schwimmen", "elytra", "boot", "reiten", "fortschritte"};
    for (int i = 0; i < ids.length; i++) {
      m.put(de[i], ids[i]);
      m.put(ids[i], ids[i]);
    }
    m.put("zeit", PLAYTIME);
    m.put("mobs", "mob_kills");
    m.put("blöcke", "mined");
    m.put("bloecke", "mined");
    m.put("fuß", "walk");
    m.put("km", "distance");
    return m;
  }

  /** "kills" → "mob_kills"; Unbekanntes bleibt (metric() meldet dann den Fehler). */
  public static String alias(String s) {
    String k = s.toLowerCase(Locale.ROOT);
    return ALIAS_MAP.getOrDefault(k, k);
  }

  public static Metric metric(String id) {
    for (Metric m : METRICS) {
      if (m.id().equals(id)) {
        return m;
      }
    }
    throw new UserException("Unbekannter Wert '" + id + "'. Möglich: " + String.join(", ", ALIASES));
  }

  public static String format(Metric m, long v) {
    return switch (m.unit()) {
      case "time" -> PlaytimeStats.duration(v);
      case "cm" -> distance(v);
      default -> String.format(Locale.GERMANY, "%,d", v);
    };
  }

  public static String distance(long cm) {
    if (cm >= 100_000) {
      double km = cm / 100_000.0;
      return String.format(Locale.GERMANY, km >= 100 ? "%,.0f km" : "%,.1f km", km);
    }
    return String.format(Locale.GERMANY, "%,d m", cm / 100);
  }
}
