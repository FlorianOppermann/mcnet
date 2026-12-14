package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.map.BlockColors;
import de.oppermann.mcnet.node.ServerFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Liest die Statistik- und Fortschrittsdateien, die Minecraft pro Spieler schreibt (world/stats, world/advancements).
 */
final class StatsFiles {

  private static final Pattern UUID_FILE = Pattern.compile("[0-9a-fA-F-]{32,36}\\.json");

  private static final Pattern ORE = Pattern.compile(".*:(.*_ore|ancient_debris)");

  private static final Set<String> WALK = Set.of("walk", "sprint", "crouch", "walk_on_water", "walk_under_water");

  private static final Set<String> RIDE = Set.of("horse", "pig", "strider", "minecart", "happy_ghast", "nautilus");

  private StatsFiles() {
  }

  static Map<String, String> usercache(ServerFiles fs, String server) {
    Map<String, String> m = new HashMap<>();
    try {
      byte[] b = fs.read(server + "/usercache.json", 4 * 1024 * 1024);
      if (b != null) {
        for (Object o : Json.arr(Json.parse(new String(b, StandardCharsets.UTF_8)))) {
          Map<String, Object> e = Json.obj(o);
          String uuid = Json.str(e, "uuid");
          String name = Json.str(e, "name");
          if (uuid != null && name != null) {
            m.put(uuid, name);
          }
        }
      }
    } catch (IOException | RuntimeException e) {
      // ohne Cache nur Spieler, die übers Proxy kamen
    }
    return m;
  }

  /** uuid → Inhalt aller &lt;uuid&gt;.json in einem Ordner (fehlt der Ordner: leer). */
  static Map<String, byte[]> jsonFiles(ServerFiles fs, String dir) throws IOException {
    Map<String, byte[]> out = new HashMap<>();
    if (!fs.exists(dir)) {
      return out;
    }
    for (ServerFiles.FileInfo f : fs.list(dir)) {
      if (f.dir() || !UUID_FILE.matcher(f.name()).matches() || f.size() > 4 * 1024 * 1024) {
        continue;
      }
      byte[] b = fs.read(dir + "/" + f.name(), 4 * 1024 * 1024);
      if (b != null) {
        out.put(f.name().substring(0, f.name().length() - 5).toLowerCase(Locale.ROOT), b);
      }
    }
    return out;
  }

  private static long num(Object o) {
    return o instanceof Number n ? n.longValue() : 0;
  }

  /** stats/&lt;uuid&gt;.json (ab 1.13) → unsere Werte. Ältere Formate ergeben eine leere Map. */
  public static Map<String, Long> parseStats(String json) {
    Map<String, Object> stats = Json.obj(Json.obj(Json.parse(json)).get("stats"));
    Map<String, Long> v = new HashMap<>();
    if (stats.isEmpty()) {
      return v;
    }
    Map<String, Object> custom = Json.obj(stats.get("minecraft:custom"));
    v.put("mob_kills", num(custom.get("minecraft:mob_kills")));
    v.put("player_kills", num(custom.get("minecraft:player_kills")));
    v.put("deaths", num(custom.get("minecraft:deaths")));
    Map<String, Object> mined = Json.obj(stats.get("minecraft:mined"));
    long minedSum = 0;
    long ores = 0;
    for (Map.Entry<String, Object> e : mined.entrySet()) {
      long n = num(e.getValue());
      minedSum += n;
      if (ORE.matcher(e.getKey()).matches()) {
        ores += n;
      }
    }
    v.put("mined", minedSum);
    v.put("ores", ores);
    long placed = 0;
    for (Map.Entry<String, Object> e : Json.obj(stats.get("minecraft:used")).entrySet()) {
      // "used" zählt jede Benutzung eines Gegenstands – Blöcke werden dabei platziert.
      if (BlockColors.knownBlock(e.getKey()) || (!e.getKey().startsWith("minecraft:") && mined.containsKey(e.getKey()))) {
        placed += num(e.getValue());
      }
    }
    v.put("placed", placed);
    long distance = 0;
    long walk = 0;
    long ride = 0;
    for (Map.Entry<String, Object> e : custom.entrySet()) {
      String k = e.getKey();
      if (!k.startsWith("minecraft:") || !k.endsWith("_one_cm")) {
        continue;
      }
      String what = k.substring(10, k.length() - 7);
      long n = num(e.getValue());
      if (what.equals("fall")) {
        continue;
      }
      distance += n;
      if (WALK.contains(what)) {
        walk += n;
      } else if (RIDE.contains(what)) {
        ride += n;
      }
    }
    v.put("distance", distance);
    v.put("walk", walk);
    v.put("ride", ride);
    v.put("swim", num(custom.get("minecraft:swim_one_cm")));
    v.put("elytra", num(custom.get("minecraft:aviate_one_cm")));
    v.put("boat", num(custom.get("minecraft:boat_one_cm")));
    return v;
  }

  /** Erledigte Fortschritte ohne Rezepte. */
  public static long countAdvancements(String json) {
    long n = 0;
    for (Map.Entry<String, Object> e : Json.obj(Json.parse(json)).entrySet()) {
      if (e.getValue() instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("done")) && !e.getKey().contains(":recipes/")) {
        n++;
      }
    }
    return n;
  }
}
