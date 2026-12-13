package de.oppermann.mcnet.demo;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.map.LiveMapTest;
import de.oppermann.mcnet.moderation.ModerationTest;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.web.Web;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Demo der Live-Karte: erzeugt eine Landschaft (2×2 Regionen), startet den öffentlichen Karten-Server. */
public class MapDemo {
  static final long SEED = 42;

  static double noise(double x, double z, double scale) {
    double sx = x / scale, sz = z / scale;
    int x0 = (int) Math.floor(sx), z0 = (int) Math.floor(sz);
    double fx = sx - x0, fz = sz - z0;
    fx = fx * fx * (3 - 2 * fx); fz = fz * fz * (3 - 2 * fz);
    double a = rnd(x0, z0), b = rnd(x0 + 1, z0), c = rnd(x0, z0 + 1), d = rnd(x0 + 1, z0 + 1);
    return (a * (1 - fx) + b * fx) * (1 - fz) + (c * (1 - fx) + d * fx) * fz;
  }

  static double rnd(int x, int z) {
    long h = x * 341873128712L + z * 132897987541L + SEED;
    h = (h ^ (h >>> 13)) * 1274126177L;
    return ((h ^ (h >>> 16)) & 0xFFFF) / 65535.0;
  }

  static int height(int x, int z) {
    double h = noise(x, z, 160) * 0.6 + noise(x, z, 48) * 0.3 + noise(x, z, 12) * 0.1;
    return (int) (40 + h * 70);
  }

  static String biome(int x, int z) {
    double t = noise(x + 9000, z - 5000, 260);
    int h = height(x, z);
    if (h > 92) return "minecraft:snowy_slopes";
    if (t > 0.66) return "minecraft:desert";
    if (t < 0.33) return "minecraft:taiga";
    return noise(x - 3000, z + 7000, 120) > 0.5 ? "minecraft:forest" : "minecraft:plains";
  }

  static String block(int x, int y, int z) {
    int h = height(x, z);
    String b = biome(x, z);
    if (y > h) {
      if (y <= 62) return y == 62 && b.contains("snowy") ? "minecraft:ice" : "minecraft:water";
      // Bäume
      if (!b.contains("desert") && h > 63 && rnd(x / 6 * 6 + 3, z / 6 * 6 + 2) > (b.contains("forest") || b.contains("taiga") ? 0.55 : 0.88)) {
        int tx = x / 6 * 6 + 3, tz = z / 6 * 6 + 2, th = height(tx, tz);
        if (th > 63) {
          int dx = x - tx, dz = z - tz, dy = y - (th + 5);
          if (dx == 0 && dz == 0 && y > th && y <= th + 4) return b.contains("taiga") ? "minecraft:spruce_log" : "minecraft:oak_log";
          if (dx * dx + dz * dz + dy * dy * 2 <= 7) return b.contains("taiga") ? "minecraft:spruce_leaves" : "minecraft:oak_leaves";
        }
      }
      if (y == h + 1 && b.contains("desert") && rnd(x, z) > 0.995) return "minecraft:cactus";
      if (y == h + 1 && !b.contains("desert") && h > 63 && rnd(x * 7, z * 3) > 0.97) return "minecraft:poppy";
      return null;
    }
    if (y < -60) return "minecraft:bedrock";
    if (y == h) {
      if (h > 95) return "minecraft:snow_block";
      if (h <= 64) return "minecraft:sand";
      if (b.contains("desert")) return "minecraft:sand";
      return "minecraft:grass_block";
    }
    if (y > h - 3) return h <= 64 || b.contains("desert") ? "minecraft:sandstone" : "minecraft:dirt";
    return "minecraft:stone";
  }

  public static void main(String[] a) throws Exception {
    int port = Integer.parseInt(a[0]);
    Path servers = Files.createTempDirectory("demo-srv");
    FakeDocker docker = new FakeDocker(servers);
    Path data = Files.createTempDirectory("demo-data");
    ProxyServer px = (ProxyServer) Proxy.newProxyInstance(MapDemo.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
        (o, m, args) -> switch (m.getName()) {
          case "getPlayer", "getServer" -> Optional.empty();
          case "getAllPlayers" -> List.of();
          case "registerServer" -> ModerationTest.rs((com.velocitypowered.api.proxy.server.ServerInfo) args[0]);
          default -> null; });
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "x", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", servers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "PixHD", "MCNET_AUTO_OP", "false"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();
    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "PixHD", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    mgr.creator().create(new ServerManager.CreateRequest("creative", ServerType.PAPER, "1.21.4", "2G", "PixHD", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    Path region = servers.resolve("survival/world/region");
    Files.createDirectories(region);
    long t0 = System.currentTimeMillis();
    for (int rx = -1; rx <= 0; rx++) {
      for (int rz = -1; rz <= 0; rz++) {
        Map<Integer, Object[]> ch = new LinkedHashMap<>();
        for (int cz = 0; cz < 32; cz++) {
          for (int cx = 0; cx < 32; cx++) {
            int bx = rx * 512 + cx * 16, bz = rz * 512 + cz * 16;
            if (Math.hypot(bx + 8, bz + 8) > 700) continue; // runde Welt-Grenze wie bei echten Welten
            ch.put(cz * 32 + cx, new Object[] {2, LiveMapTest.nbt(LiveMapTest.chunk((x, y, z) -> y > 130 ? null : block(bx + x, y, bz + z),
                (x, z) -> biome(bx + x, bz + z), true, "minecraft:full"))});
          }
        }
        Files.write(region.resolve("r." + rx + "." + rz + ".mca"), LiveMapTest.region(ch));
      }
    }
    System.out.println("Welt erzeugt in " + (System.currentTimeMillis() - t0) + " ms");
    st.setLiveMap("survival", true);
    LiveMap map = new LiveMap(mgr, st, data.resolve("map-cache"), TestSupport.LOG);
    long now = System.currentTimeMillis();
    Map<String, LiveMap.Pos> pos = new LinkedHashMap<>();
    pos.put("PixHD", new LiveMap.Pos("PixHD", 40, 70, -25, "overworld", now));
    pos.put("Freund1", new LiveMap.Pos("Freund1", -180, 80, 120, "overworld", now));
    pos.put(".Steve", new LiveMap.Pos(".Steve", 12, 60, 300, "nether", now));
    map.updatePositions("survival", pos);
    // Positionen frisch halten (sonst gelten sie nach 20 s als veraltet)
    Thread keep = new Thread(() -> {
      for (int i = 0; ; i++) {
        try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        long t = System.currentTimeMillis();
        Map<String, LiveMap.Pos> p = new LinkedHashMap<>();
        p.put("PixHD", new LiveMap.Pos("PixHD", 40 + i * 2, 70, -25, "overworld", t));
        p.put("Freund1", new LiveMap.Pos("Freund1", -180, 80, 120 - i, "overworld", t));
        p.put(".Steve", new LiveMap.Pos(".Steve", 12, 60, 300, "nether", t));
        map.updatePositions("survival", p);
      }
    });
    keep.setDaemon(true);
    keep.start();
    Web w = Web.publicMap(port, map, TestSupport.LOG);
    w.start();
    System.out.println("MAP http://127.0.0.1:" + port + "/map/");
    Thread.sleep(Long.MAX_VALUE);
  }
}
