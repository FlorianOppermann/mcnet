package de.oppermann.mcnet.map;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.moderation.ModerationTest;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.Web;
import de.oppermann.mcnet.web.WebRequest;
import de.oppermann.mcnet.web.WebResponse;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;

/** Etappe 5: Live-Karte – Region-Dateien lesen, malen, Kacheln, Knoten, HTTP, Befehle. */
public class LiveMapTest {

  // ============================================================ NBT schreiben (nur für den Test)

  static void tag(DataOutputStream o, String name, Object v) throws IOException {
    int type = typeOf(v);
    if (name != null) { o.writeByte(type); o.writeUTF(name); }
    payload(o, v);
  }

  static int typeOf(Object v) {
    if (v instanceof Byte) return 1; if (v instanceof Short) return 2; if (v instanceof Integer) return 3;
    if (v instanceof Long) return 4; if (v instanceof Float) return 5; if (v instanceof Double) return 6;
    if (v instanceof byte[]) return 7; if (v instanceof String) return 8; if (v instanceof List) return 9;
    if (v instanceof Map) return 10; if (v instanceof int[]) return 11; if (v instanceof long[]) return 12;
    throw new IllegalArgumentException(String.valueOf(v));
  }

  @SuppressWarnings("unchecked")
  static void payload(DataOutputStream o, Object v) throws IOException {
    switch (typeOf(v)) {
      case 1 -> o.writeByte((Byte) v);
      case 2 -> o.writeShort((Short) v);
      case 3 -> o.writeInt((Integer) v);
      case 4 -> o.writeLong((Long) v);
      case 5 -> o.writeFloat((Float) v);
      case 6 -> o.writeDouble((Double) v);
      case 7 -> { o.writeInt(((byte[]) v).length); o.write((byte[]) v); }
      case 8 -> o.writeUTF((String) v);
      case 9 -> { List<Object> l = (List<Object>) v; o.writeByte(l.isEmpty() ? 0 : typeOf(l.get(0))); o.writeInt(l.size()); for (Object e : l) payload(o, e); }
      case 10 -> { for (Map.Entry<String, Object> e : ((Map<String, Object>) v).entrySet()) tag(o, e.getKey(), e.getValue()); o.writeByte(0); }
      case 11 -> { int[] a = (int[]) v; o.writeInt(a.length); for (int x : a) o.writeInt(x); }
      default -> { long[] a = (long[]) v; o.writeInt(a.length); for (long x : a) o.writeLong(x); }
    }
  }

  public static byte[] nbt(Map<String, Object> root) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    DataOutputStream o = new DataOutputStream(b);
    o.writeByte(10); o.writeUTF("");
    payload(o, root);
    o.flush();
    return b.toByteArray();
  }

  /** Werte ohne Überlauf über long-Grenzen packen (Format ab 1.16). */
  static long[] pack(int[] values, int bits) {
    int per = 64 / bits;
    long[] out = new long[(values.length + per - 1) / per];
    for (int i = 0; i < values.length; i++) out[i / per] |= ((long) values[i] & ((1L << bits) - 1)) << ((i % per) * bits);
    return out;
  }

  /** Eine Spalte von unten nach oben: y → Blockname. */
  public interface Column { String at(int x, int y, int z); }

  /** Chunk mit Sektionen -4..19 aus einer Spalten-Funktion; biome(x,z) liefert den Biom-Namen. */
  public static Map<String, Object> chunk(Column col, java.util.function.BiFunction<Integer, Integer, String> biome, boolean heightmap, String status) {
    List<Object> sections = new ArrayList<>();
    int[] top = new int[256];
    Arrays.fill(top, -65);
    for (int sy = -4; sy <= 19; sy++) {
      List<String> pal = new ArrayList<>();
      int[] idx = new int[4096];
      for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
        String b = col.at(x, sy * 16 + y, z);
        if (b == null) b = "minecraft:air";
        int i = pal.indexOf(b);
        if (i < 0) { pal.add(b); i = pal.size() - 1; }
        idx[(y << 8) | (z << 4) | x] = i;
        if (!b.equals("minecraft:air")) top[z * 16 + x] = Math.max(top[z * 16 + x], sy * 16 + y);
      }
      List<Object> palette = new ArrayList<>();
      for (String n : pal) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("Name", n);
        if (n.endsWith("_leaves")) e.put("Properties", new LinkedHashMap<>(Map.of("persistent", "false", "waterlogged", "false")));
        palette.add(e);
      }
      Map<String, Object> bs = new LinkedHashMap<>();
      bs.put("palette", palette);
      if (pal.size() > 1) bs.put("data", pack(idx, Math.max(4, RegionRenderer.ceilLog2(pal.size()))));
      List<String> bpal = new ArrayList<>();
      int[] bidx = new int[64];
      for (int y = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++) {
        String b = biome.apply(x * 4, z * 4);
        int i = bpal.indexOf(b);
        if (i < 0) { bpal.add(b); i = bpal.size() - 1; }
        bidx[(y << 4) | (z << 2) | x] = i;
      }
      Map<String, Object> bi = new LinkedHashMap<>();
      bi.put("palette", new ArrayList<Object>(bpal));
      if (bpal.size() > 1) bi.put("data", pack(bidx, RegionRenderer.ceilLog2(bpal.size())));
      Map<String, Object> sec = new LinkedHashMap<>();
      sec.put("Y", (byte) sy);
      sec.put("block_states", bs);
      sec.put("biomes", bi);
      sec.put("BlockLight", new byte[2048]); // wird übersprungen? nein – gehört zur Sektion, stört aber nicht
      sections.add(sec);
    }
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("DataVersion", 4325);
    root.put("xPos", 0);
    root.put("zPos", 0);
    root.put("yPos", -4);
    root.put("Status", status);
    root.put("block_entities", List.of(new LinkedHashMap<>(Map.of("id", "minecraft:chest", "x", 1, "y", 64, "z", 1))));
    root.put("sections", sections);
    if (heightmap) {
      int[] hv = new int[256];
      for (int i = 0; i < 256; i++) hv[i] = top[i] + 64 + 1;
      root.put("Heightmaps", new LinkedHashMap<>(Map.of("WORLD_SURFACE", pack(hv, 9), "MOTION_BLOCKING", pack(hv, 9))));
    }
    root.put("structures", new LinkedHashMap<>(Map.of("starts", new LinkedHashMap<>())));
    return root;
  }

  static java.util.Set<String> pngs(Path dir) throws IOException {
    try (java.util.stream.Stream<Path> w = Files.walk(dir)) {
      return w.filter(p -> p.toString().endsWith(".png")).map(p -> dir.relativize(p).toString()).collect(java.util.stream.Collectors.toSet());
    }
  }

  /** Format ab Minecraft 26.3 (DataVersion 5009): gepackte Daten als Byte-Array statt Long-Array. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> as26_3(Map<String, Object> chunk) {
    chunk.put("DataVersion", 5009);
    for (Object o : (List<Object>) chunk.get("sections")) {
      Map<String, Object> sec = (Map<String, Object>) o;
      // Palette: Liste von Namen; mit Eigenschaften {id, properties} – gemischte Listen packen Texte in {"": Name}
      Map<String, Object> bs0 = (Map<String, Object>) sec.get("block_states");
      List<Object> pal = new ArrayList<>();
      boolean mixed = false;
      for (Object e : (List<Object>) bs0.get("palette")) {
        mixed |= ((Map<String, Object>) e).containsKey("Properties");
      }
      for (Object e : (List<Object>) bs0.get("palette")) {
        Map<String, Object> m = (Map<String, Object>) e;
        if (m.containsKey("Properties")) {
          Map<String, Object> c = new LinkedHashMap<>();
          c.put("id", m.get("Name"));
          c.put("properties", m.get("Properties"));
          pal.add(c);
        } else if (mixed) {
          pal.add(new LinkedHashMap<>(Map.of("", m.get("Name"))));
        } else {
          pal.add(m.get("Name"));
        }
      }
      bs0.put("palette", pal);
      for (String k : List.of("block_states", "biomes")) {
        Map<String, Object> m = (Map<String, Object>) sec.get(k);
        if (m.get("data") instanceof long[] l) {
          ByteBuffer b = ByteBuffer.allocate(l.length * 8);
          b.asLongBuffer().put(l);
          m.put("data", b.array());
        }
      }
    }
    if (chunk.get("Heightmaps") instanceof Map<?, ?> hm) {
      for (Map.Entry<String, Object> e : ((Map<String, Object>) hm).entrySet()) {
        long[] l = (long[]) e.getValue();
        ByteBuffer b = ByteBuffer.allocate(l.length * 8);
        b.asLongBuffer().put(l);
        e.setValue(b.array());
      }
    }
    return chunk;
  }

  /** Einfacher LZ4-Packer (gierig, Hash über 4 Bytes) im LZ4Block-Format von lz4-java, in 64-KB-Blöcken. */
  static byte[] lz4Block(byte[] raw) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (int p = 0; p < raw.length; p += 65536) {
      int n = Math.min(65536, raw.length - p);
      byte[] c = lz4(Arrays.copyOfRange(raw, p, p + n));
      boolean rawBlock = (p / 65536) % 3 == 2; // ab und zu einen unkomprimierten Block einstreuen
      byte[] body = rawBlock ? Arrays.copyOfRange(raw, p, p + n) : c;
      out.writeBytes("LZ4Block".getBytes(StandardCharsets.US_ASCII));
      out.write((rawBlock ? 0x10 : 0x20) | 6);
      ByteBuffer h = ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(body.length).putInt(n).putInt(0);
      out.writeBytes(h.array());
      out.writeBytes(body);
    }
    out.writeBytes("LZ4Block".getBytes(StandardCharsets.US_ASCII));
    out.write(0x10);
    out.writeBytes(new byte[12]);
    return out.toByteArray();
  }

  static byte[] lz4(byte[] in) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int[] table = new int[1 << 12];
    Arrays.fill(table, -1);
    int anchor = 0;
    int i = 0;
    while (i + 4 <= in.length) {
      int h = ((in[i] & 0xFF) | (in[i + 1] & 0xFF) << 8 | (in[i + 2] & 0xFF) << 16 | (in[i + 3] & 0xFF) << 24) * -1640531535 >>> 20;
      int cand = table[h];
      table[h] = i;
      if (cand >= 0 && i - cand < 65536 && in[cand] == in[i] && in[cand + 1] == in[i + 1] && in[cand + 2] == in[i + 2] && in[cand + 3] == in[i + 3]) {
        int ml = 4;
        while (i + ml < in.length && in[cand + ml] == in[i + ml]) ml++;
        seq(out, in, anchor, i - anchor, i - cand, ml);
        i += ml;
        anchor = i;
      } else {
        i++;
      }
    }
    seq(out, in, anchor, in.length - anchor, 0, 0);
    return out.toByteArray();
  }

  static void seq(ByteArrayOutputStream out, byte[] in, int from, int lit, int offset, int ml) {
    int m = ml == 0 ? 0 : ml - 4;
    out.write((Math.min(lit, 15) << 4) | Math.min(m, 15));
    if (lit >= 15) { int r = lit - 15; while (r >= 255) { out.write(255); r -= 255; } out.write(r); }
    out.write(in, from, lit);
    if (ml == 0) return;
    out.write(offset & 0xFF);
    out.write(offset >> 8);
    if (m >= 15) { int r = m - 15; while (r >= 255) { out.write(255); r -= 255; } out.write(r); }
  }

  public static byte[] region(Map<Integer, Object[]> chunks) throws IOException {
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    byte[] header = new byte[8192];
    int sector = 2;
    for (Map.Entry<Integer, Object[]> e : new TreeMap<>(chunks).entrySet()) {
      int comp = (Integer) e.getValue()[0];
      byte[] raw = (byte[]) e.getValue()[1];
      byte[] data;
      if (comp == 2) { ByteArrayOutputStream b = new ByteArrayOutputStream(); try (DeflaterOutputStream d = new DeflaterOutputStream(b)) { d.write(raw); } data = b.toByteArray(); }
      else if (comp == 1) { ByteArrayOutputStream b = new ByteArrayOutputStream(); try (GZIPOutputStream d = new GZIPOutputStream(b)) { d.write(raw); } data = b.toByteArray(); }
      else if (comp == 4) data = lz4Block(raw);
      else data = raw;
      int len = data.length + 1;
      int sectors = (len + 4 + 4095) / 4096;
      int i = e.getKey();
      header[i * 4] = (byte) (sector >> 16); header[i * 4 + 1] = (byte) (sector >> 8); header[i * 4 + 2] = (byte) sector; header[i * 4 + 3] = (byte) sectors;
      byte[] block = new byte[sectors * 4096];
      ByteBuffer.wrap(block).putInt(len).put((byte) comp).put(data);
      body.write(block);
      sector += sectors;
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(header);
    out.write(body.toByteArray());
    return out.toByteArray();
  }

  /** Testlandschaft (Oberwelt). */
  static String land(int x, int y, int z) {
    if (y < -60) return "minecraft:bedrock";
    if (x < 4) { // Wassergraben: Sand bei 60, Wasser 61..64
      if (y < 60) return "minecraft:stone";
      if (y == 60) return "minecraft:sand";
      return y <= 64 ? "minecraft:water" : null;
    }
    int ground = (x == 14 && z >= 8) ? 66 : 64;  // Stufe für die Schattierung
    if (y < ground - 1) return "minecraft:stone";
    if (y == ground - 1) return "minecraft:dirt";
    if (y == ground) return "minecraft:grass_block";
    if (x == 8 && z == 8 && y == 65) return "minecraft:torch";
    if (x == 10 && (y == 66 || y == 67)) return "minecraft:oak_leaves";
    if (x == 12 && y == 65) return "create:andesite_casing";
    if (x == 13 && y == 65) return "weirdmod:thing";
    return null;
  }

  static String nether(int x, int y, int z) {
    if (y > 127) return null;
    if (y == 127 || y < 1) return "minecraft:bedrock";
    if (y >= 120 && y <= 126) return "minecraft:netherrack";
    if (y >= 70 && y < 120) return null;
    if (y == 69) return "minecraft:crimson_nylium";
    return "minecraft:netherrack";
  }

  static int px(int[] a, int x, int z) { return a[z * 512 + x]; }
  static int bright(int c) { return ((c >> 16) & 255) + ((c >> 8) & 255) + (c & 255); }

  static byte[] overworld() throws IOException {
    Map<Integer, Object[]> ch = new LinkedHashMap<>();
    ch.put(0, new Object[] {2, nbt(chunk(LiveMapTest::land, (x, z) -> z >= 8 ? "minecraft:swamp" : "minecraft:plains", true, "minecraft:full"))});
    Map<String, Object> old = new LinkedHashMap<>(Map.of("DataVersion", 1343, "Level", new LinkedHashMap<>(Map.of("xPos", 1))));
    ch.put(1, new Object[] {2, nbt(old)});
    ch.put(2, new Object[] {2, nbt(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:features"))});
    ch.put(3, new Object[] {2, "kaputt kaputt kaputt".getBytes()});
    ch.put(32, new Object[] {1, nbt(chunk((x, y, z) -> y < 64 ? "minecraft:dirt" : y == 64 ? "minecraft:grass_block" : null, (x, z) -> "minecraft:plains", false, "full"))});
    return region(ch);
  }

  static byte[] netherRegion() throws IOException {
    Map<Integer, Object[]> ch = new LinkedHashMap<>();
    ch.put(0, new Object[] {2, nbt(chunk(LiveMapTest::nether, (x, z) -> "minecraft:crimson_forest", false, "minecraft:full"))});
    return region(ch);
  }

  // ============================================================ Velocity-Attrappen

  static final Map<String, List<String>> msgs = new ConcurrentHashMap<>();
  static final Map<String, Player> players = new ConcurrentHashMap<>();

  static Player player(String name, String server) {
    UUID id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    List<String> box = msgs.computeIfAbsent(name, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
    Player p = (Player) Proxy.newProxyInstance(LiveMapTest.class.getClassLoader(), new Class<?>[]{Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUsername" -> name;
          case "getUniqueId" -> id;
          case "sendRichMessage" -> { box.add(String.valueOf(a[0])); yield null; }
          case "hasPermission" -> false;
          case "getCurrentServer" -> Optional.of((com.velocitypowered.api.proxy.ServerConnection) Proxy.newProxyInstance(
              LiveMapTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ServerConnection.class},
              (o2, m2, a2) -> m2.getName().equals("getServerInfo")
                  ? new com.velocitypowered.api.proxy.server.ServerInfo(server, java.net.InetSocketAddress.createUnresolved(server, 1)) : null));
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0]; case "toString" -> "Player " + name;
          default -> null; });
    players.put(name.toLowerCase(), p);
    return p;
  }

  static SimpleCommand.Invocation inv(com.velocitypowered.api.command.CommandSource src, String... args) {
    return (SimpleCommand.Invocation) Proxy.newProxyInstance(LiveMapTest.class.getClassLoader(), new Class<?>[]{SimpleCommand.Invocation.class},
        (o, m, a) -> switch (m.getName()) { case "source" -> src; case "arguments" -> args; default -> null; });
  }

  static String last(String n) { List<String> l = msgs.getOrDefault(n, List.of()); return l.isEmpty() ? "" : l.get(l.size() - 1); }
  static boolean got(String n, String part) { return msgs.getOrDefault(n, List.of()).stream().anyMatch(x -> x.contains(part)); }

  static WebRequest get(String path, String... query) {
    WebRequest r = new WebRequest();
    r.method = "GET";
    r.path = path;
    for (int i = 0; i + 1 < query.length; i += 2) r.query.put(query[i], query[i + 1]);
    r.remote = "10.0.0.1";
    return r;
  }

  @Test
  void rendersRegionsAndServesTiles() throws Exception {
    // ============================================================ Farben
    BlockColors.Info grass = BlockColors.of("minecraft:grass_block");
    assertTrue((grass.flags() & BlockColors.TINT_GRASS) != 0 && grass.rgb() == 0x939393, "Farbtabelle (MCA Selector) geladen: Gras = Graustufe + Tönung");
    assertTrue(BlockColors.of("minecraft:torch").invisible() && BlockColors.of("minecraft:poppy").invisible()
        && BlockColors.of("minecraft:air").invisible() && BlockColors.of("minecraft:glass").invisible(), "Fackel, Blume, Luft, Glas: durchsichtig");
    assertTrue(BlockColors.of("minecraft:kelp").water() && BlockColors.of("minecraft:seagrass").water(), "Seetang zählt als Wasser");
    assertTrue(BlockColors.of("minecraft:cherry_planks").rgb() == 0xE2B2AC && BlockColors.of("minecraft:blue_wool").rgb() == 0x35399D, "Echte Blockfarben");
    assertTrue(BlockColors.of("minecraft:some_new_block_2027").rgb() != 0, "Unbekannter Vanilla-Block bekommt eine Farbe");
    assertTrue(BlockColors.of("create:andesite_casing").rgb() == 0x9C9E91 && BlockColors.of("biomesoplenty:fir_log").rgb() == 0x6B5332
        && (BlockColors.of("biomesoplenty:fir_leaves").flags() & BlockColors.TINT_FOLIAGE) == 0, "Mod-Blöcke nach Namen geschätzt");
    assertTrue(BlockColors.biome("minecraft:swamp").grass() != BlockColors.biome("minecraft:plains").grass()
        && BlockColors.biome("terralith:snowy_maple_forest").water() == BlockColors.biome("minecraft:snowy_plains").water(), "Biome inkl. Mod-Biome");
    assertTrue(BlockColors.tint(0x808080, 0xFF0000) == 0x7F0000, "Tönung wie in Minecraft (abgerundet)");

    // ============================================================ Region malen
    byte[] mca = overworld();
    long t0 = System.nanoTime();
    RegionRenderer.Result r = RegionRenderer.renderRegion(mca, RegionRenderer.Kind.SURFACE);
    long ms = (System.nanoTime() - t0) / 1_000_000;
    assertTrue(r.chunks() == 2 && r.skippedOld() == 1 && r.errors() == 1, "2 Chunks gemalt, 1 alter übersprungen, 1 kaputter ignoriert: " + r);
    int[] a = r.argb();
    BlockColors.Biome plains = BlockColors.biome("minecraft:plains");
    BlockColors.Biome swamp = BlockColors.biome("minecraft:swamp");
    int plainsGrass = 0xFF000000 | BlockColors.tint(grass.rgb(), plains.grass());
    int swampGrass = 0xFF000000 | BlockColors.tint(grass.rgb(), swamp.grass());
    assertTrue(px(a, 5, 3) == plainsGrass, "Gras in der Ebene: " + Integer.toHexString(px(a, 5, 3)) + " = " + Integer.toHexString(plainsGrass));
    assertTrue(px(a, 5, 12) == swampGrass, "Gras im Sumpf (Biom-Tönung)");
    assertTrue(px(a, 8, 8) == swampGrass, "Fackel ist unsichtbar – man sieht das Gras darunter");
    int leaves = 0xFF000000 | BlockColors.tint(BlockColors.of("minecraft:oak_leaves").rgb(), plains.foliage());
    assertTrue(px(a, 10, 5) == leaves, "Laub mit Biom-Tönung");
    assertTrue(px(a, 12, 5) == (0xFF000000 | 0x9C9E91), "Mod-Block (Create-Gehäuse)");
    int w = px(a, 2, 5);
    assertTrue((w >>> 24) == 255 && (w & 255) > ((w >> 16) & 255) && (w & 255) > ((w >> 8) & 255), "Wasser über Sand ist blau: " + Integer.toHexString(w));
    assertTrue(bright(px(a, 14, 8)) > bright(px(a, 14, 9)) && bright(px(a, 14, 7)) == bright(px(a, 5, 7)), "Höhen-Schattierung an der Stufe");
    assertTrue(px(a, 5, 16 + 5) == plainsGrass, "Chunk ohne Heightmap (GZIP) wird von oben gesucht");
    assertTrue(px(a, 16 + 5, 5) == 0 && px(a, 32 + 5, 5) == 0 && px(a, 300, 300) == 0, "Alte, unfertige und fehlende Chunks bleiben durchsichtig");
    assertTrue(ms < 5000, "Region gemalt in " + ms + " ms");
    Map<Integer, Object[]> neu = new LinkedHashMap<>();
    neu.put(0, new Object[] {2, nbt(as26_3(chunk(LiveMapTest::land, (x, z) -> z >= 8 ? "minecraft:swamp" : "minecraft:plains", true, "minecraft:full")))});
    RegionRenderer.Result r26 = RegionRenderer.renderRegion(region(neu), RegionRenderer.Kind.SURFACE);
    boolean same = r26.chunks() == 1 && r26.dataVersion() == 5009;
    for (int z = 0; z < 16 && same; z++) for (int x = 0; x < 16; x++) same &= px(r26.argb(), x, z) == px(a, x, z);
    assertTrue(same, "Format ab Minecraft 26.3 (Byte-Arrays) sieht genauso aus: " + r26.chunks() + " Chunks, DV " + r26.dataVersion());
    Map<String, Object> wl = as26_3(chunk(LiveMapTest::land, (x, z) -> "minecraft:forest", true, "minecraft:full"));
    String pals = String.valueOf(((Map<?, ?>) ((Map<?, ?>) ((List<?>) wl.get("sections")).get(8)).get("block_states")).get("palette"));
    assertTrue(pals.contains("minecraft:stone") && !pals.contains("Name"), "Test-Chunk hat das neue Paletten-Format: " + pals);
    String pals2 = String.valueOf(((Map<?, ?>) ((Map<?, ?>) ((List<?>) wl.get("sections")).get(9)).get("block_states")).get("palette"));
    assertTrue(pals.contains("id=minecraft:oak_leaves") && pals.contains("{=minecraft:stone}") || pals2.contains("id=minecraft:oak_leaves"), "… auch gemischt");
    assertTrue(RegionRenderer.paletteEntry("minecraft:grass_block").rgb() == BlockColors.of("minecraft:grass_block").rgb()
        && RegionRenderer.paletteEntry(new LinkedHashMap<>(Map.of("", "minecraft:oak_stairs", "properties", Map.of("waterlogged", "true")))).rgb()
            == BlockColors.of("minecraft:oak_stairs").rgb()
        && RegionRenderer.paletteEntry(new LinkedHashMap<>(Map.of("", "minecraft:kelp_plant"))).water()
        && RegionRenderer.paletteEntry(new LinkedHashMap<>(Map.of("Name", "minecraft:short_grass", "Properties", Map.of("waterlogged", "true")))).water(),
        "Paletten-Einträge alt und neu (Text, {\"\": Name}, waterlogged)");
    // LZ4 (region-file-compression=lz4)
    byte[] big = nbt(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:full"));
    Map<Integer, Object[]> lz = new LinkedHashMap<>();
    lz.put(0, new Object[] {4, big});
    lz.put(1, new Object[] {4, nbt(as26_3(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:full")))});
    RegionRenderer.Result rl = RegionRenderer.renderRegion(region(lz), RegionRenderer.Kind.SURFACE);
    boolean lzSame = rl.chunks() == 2 && rl.errors() == 0;
    for (int z = 0; z < 16 && lzSame; z++) for (int x = 0; x < 16; x++) lzSame &= px(rl.argb(), x, z) == px(rl.argb(), x + 16, z);
    assertTrue(lzSame && Arrays.equals(RegionRenderer.lz4Block(lz4Block(big), 0, lz4Block(big).length), big),
        "LZ4-komprimierte Regionen: " + rl.chunks() + " Chunks, " + rl.errors() + " Fehler");
    // Übersprungene Chunks werden für die Diagnose gezählt
    Map<Integer, Object[]> part = new LinkedHashMap<>();
    part.put(0, new Object[] {2, nbt(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:noise"))});
    part.put(1, new Object[] {2, nbt(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:noise"))});
    part.put(2, new Object[] {2, nbt(chunk(LiveMapTest::land, (x, z) -> "minecraft:plains", true, "minecraft:structure_starts"))});
    RegionRenderer.Result rp = RegionRenderer.renderRegion(region(part), RegionRenderer.Kind.SURFACE);
    assertTrue(rp.parsed() == 0 && rp.skippedText().equals("noise 2, structure_starts 1"), "Diagnose zählt unfertige Chunks: " + rp.skippedText());
    // Höhenkarte im neuen Format wird nicht benutzt (falsche Werte stören nicht)
    Map<String, Object> badHm = as26_3(chunk(LiveMapTest::land, (x, z) -> z >= 8 ? "minecraft:swamp" : "minecraft:plains", false, "minecraft:full"));
    ByteBuffer zero = ByteBuffer.allocate(37 * 8);
    badHm.put("Heightmaps", new LinkedHashMap<>(Map.of("WORLD_SURFACE", zero.array())));
    Map<Integer, Object[]> hmr = new LinkedHashMap<>();
    hmr.put(0, new Object[] {2, nbt(badHm)});
    int[] hmA = RegionRenderer.renderRegion(region(hmr), RegionRenderer.Kind.SURFACE).argb();
    boolean hmSame = true;
    for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) hmSame &= px(hmA, x, z) == px(a, x, z);
    assertTrue(hmSame, "Höhenkarte ab 26.3 wird ignoriert – Oberfläche trotzdem richtig");
    assertTrue(RegionRenderer.bitsFor(4096, 256, 4) == 4 && RegionRenderer.bitsFor(4096, 820, 12) == 12 && RegionRenderer.bitsFor(4096, 820, 4) == 11
        && RegionRenderer.bitsFor(64, 4, 4) == 4 && RegionRenderer.bitsFor(64, 4, 3) == 3, "Bit-Breite aus der Datenlänge");
    int[] n = RegionRenderer.renderRegion(netherRegion(), RegionRenderer.Kind.CEILING).argb();
    int nylium = 0xFF000000 | BlockColors.of("minecraft:crimson_nylium").rgb();
    assertTrue(px(n, 4, 4) == nylium, "Nether: unter der Bedrock-Decke gemalt (Nylium statt Grundgestein)");
    int[] nTop = RegionRenderer.renderRegion(netherRegion(), RegionRenderer.Kind.SURFACE).argb();
    assertTrue(px(nTop, 4, 4) == (0xFF000000 | BlockColors.of("minecraft:bedrock").rgb()), "… von oben sähe man nur die Decke");
    assertTrue(RegionRenderer.renderRegion(new byte[100], RegionRenderer.Kind.SURFACE).chunks() == 0, "Zu kurze Datei: leer statt Fehler");

    // PNG & Verkleinern
    byte[] png = RegionRenderer.png(a, 512, 512);
    assertTrue(Arrays.equals(RegionRenderer.unpng(png, 512, 512), a) && png.length < 200_000, "PNG hin und zurück (" + png.length + " Bytes)");
    int[] q = RegionRenderer.downscale(a, null, null, a);
    assertTrue(q[(2 / 2) * 512 + 10 / 2] == avg(a, 10, 2) && q[300 * 512 + 300] == 0 && q[(256 + 2) * 512 + 256 + 5] == avg(a, 10, 4), "Übersicht aus vier Kacheln");

    // ============================================================ Positionen
    LiveMap.Pos p1 = LiveMap.parse("Florian", "Florian has the following entity data: [12.5d, 64.0d, -3.25d]",
        "Florian has the following entity data: \"minecraft:the_nether\"", 5);
    assertTrue(p1 != null && p1.x() == 12.5 && p1.z() == -3.25 && p1.dim().equals("nether"), "RCON-Antwort gelesen: " + p1);
    LiveMap.Pos p2 = LiveMap.parse(".Steve", "§e.Steve§r has the following entity data: [1.0E-4d, 70.0d, 300.0d]",
        "\"twilightforest:twilight_forest\"", 5);
    assertTrue(p2 != null && p2.dim().equals("twilightforest~twilight_forest") && p2.z() == 300, "Bedrock-Name, Farbcodes, Mod-Dimension");
    assertTrue(LiveMap.parse("x", "No entity was found", "", 5) == null, "Unbekannter Spieler → keine Position");

    // ============================================================ Netzwerk mit lokalem Server und Homelab-Knoten
    Path servers = Files.createTempDirectory("srv");
    FakeDocker local = new FakeDocker(servers);
    Path nodeServers = Files.createTempDirectory("node");
    FakeDocker node = new FakeDocker(nodeServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px = (ProxyServer) Proxy.newProxyInstance(LiveMapTest.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
        (o, m, args2) -> switch (m.getName()) {
          case "getPlayer" -> Optional.ofNullable(players.get(String.valueOf(args2[0]).toLowerCase()));
          case "getAllPlayers" -> List.copyOf(players.values());
          case "getServer" -> Optional.empty();
          case "registerServer" -> ModerationTest.rs((com.velocitypowered.api.proxy.server.ServerInfo) args2[0]);
          default -> null; });
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", servers.toString(), "MCNET_DOCKER_URL", local.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "5", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    Files.writeString(data.resolve("nodes.properties"), "homelab.docker=" + node.url() + "\nhomelab.address=100.64.1.2\nhomelab.dir=/opt/mcnet-node/servers\nhomelab.maxram=5G\nhomelab.ports=25600-25609\n");
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();
    McCommand mc = new McCommand(px, mgr, st, cfg);
    AuditLog audit = new AuditLog(data.resolve("audit.log"), TestSupport.LOG, 90);
    mc.setTools(new ModerationService(px, mgr, st, mc, new ModerationStore(data.resolve("mod.json"), TestSupport.LOG), audit));
    LiveMap map = new LiveMap(mgr, st, data.resolve("map-cache"), TestSupport.LOG);
    map.setOnline(() -> List.copyOf(players.values()));
    map.setPublicUrl("", 8100);
    mc.setMap(map);

    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    mgr.creator().create(new ServerManager.CreateRequest("heim", ServerType.FABRIC, "1.21.4", "2G", "Florian", Map.of("node", "homelab")), m -> {}).get(60, TimeUnit.SECONDS);
    // Paper-Layout lokal, Fabric-Layout mit eigenem level-name und Mod-Dimension auf dem Knoten
    Files.createDirectories(servers.resolve("survival/world/region"));
    Files.write(servers.resolve("survival/world/region/r.0.0.mca"), mca);
    Files.write(servers.resolve("survival/world/region/r.-1.0.mca"), mca);
    Files.write(servers.resolve("survival/world/region/r.5.5.mca"), new byte[100]); // zu klein → ignoriert
    Files.createDirectories(servers.resolve("survival/world_nether/DIM-1/region"));
    Files.write(servers.resolve("survival/world_nether/DIM-1/region/r.0.0.mca"), netherRegion());
    Files.writeString(nodeServers.resolve("heim/server.properties"), "motd=x\nlevel-name=mondwelt\n");
    for (String dir : List.of("mondwelt/region", "mondwelt/DIM-1/region", "mondwelt/dimensions/twilightforest/twilight_forest/region")) {
      Files.createDirectories(nodeServers.resolve("heim/" + dir));
      Files.write(nodeServers.resolve("heim/" + dir + "/r.0.0.mca"), dir.contains("DIM-1") ? netherRegion() : mca);
    }
    List<ServerFiles.FileInfo> li = mgr.filesOf(mgr.get("heim")).list("heim/mondwelt/region");
    assertTrue(li.size() == 1 && li.get(0).mtime() > 0 && mgr.filesOf(mgr.get("survival")).list("survival/world/region").get(0).mtime() > 0, "Dateilisten mit Änderungszeit (Knoten und lokal)");

    Player florian = player("Florian", "lobby");
    Player tom = player("Tom", "survival");
    st.setAddress("mc.example.de");

    // ============================================================ Ein-/Ausschalten
    assertTrue(!map.enabled("survival") && map.servers().isEmpty(), "Ohne Einschalten keine Karte");
    mc.dispatch(tom, new String[] {"livemap", "survival", "on"});
    assertTrue(!st.hasLiveMap("survival") && last("Tom").contains("nur Admins"), "Nur Admins schalten Karten ein");
    mc.dispatch(florian, new String[] {"livemap", "survival", "on"});
    mc.dispatch(florian, new String[] {"livemap", "heim", "on"});
    assertTrue(st.hasLiveMap("survival") && st.hasLiveMap("heim") && got("Florian", "im Hintergrund gemalt"), "Karte für survival und heim an");
    assertTrue(audit.query("livemap", null, 0, 5).size() == 2, "Ein-/Ausschalten im Protokoll");
    for (int i = 0; i < 300 && msgs.get("Florian").stream().filter(x -> x.contains("Karte fertig")).count() < 2; i++) Thread.sleep(100);
    assertTrue(msgs.get("Florian").stream().filter(x -> x.contains("Karte fertig")).count() == 2, "Vorrendern fertig gemeldet: " + msgs.get("Florian"));
    Path cache = data.resolve("map-cache");
    assertTrue(Files.exists(cache.resolve("survival/overworld/0/0_0.png")) && Files.exists(cache.resolve("survival/overworld/0/-1_0.png"))
        && Files.exists(cache.resolve("survival/overworld/-1/-1_0.png")) && Files.exists(cache.resolve("survival/overworld/-5/0_0.png"))
        && Files.exists(cache.resolve("survival/nether/0/0_0.png")), "Kacheln aller Zoomstufen im Cache");

    // Diagnose
    List<String> diag = map.diagnose(mgr.get("survival"));
    assertTrue(diag.stream().anyMatch(x -> x.contains("Oberwelt") && x.contains("2 Regionen") && x.contains("2 gemalt") && x.contains("DataVersion 4325"))
        && diag.stream().anyMatch(x -> x.contains("Kacheln im Zwischenspeicher")), "Diagnose: " + diag);
    // neuer Renderer → alter Cache wird verworfen und neu gemalt
    java.util.Set<String> pngsBefore = pngs(cache);
    Files.writeString(cache.resolve("version.txt"), "1");
    LiveMap map2 = new LiveMap(mgr, st, cache, TestSupport.LOG);
    assertTrue(!Files.exists(cache.resolve("survival")) && Files.readString(cache.resolve("version.txt")).equals(String.valueOf(RegionRenderer.VERSION)),
        "Renderer-Update: alter Kachel-Cache verworfen");
    map2.rebuildIfNeeded();
    for (int i = 0; i < 600 && !pngs(cache).containsAll(pngsBefore); i++) Thread.sleep(100);
    assertTrue(pngs(cache).containsAll(pngsBefore) && Files.exists(cache.resolve("heim/overworld/0/0_0.png")),
        "… und automatisch neu gemalt (" + pngs(cache).size() + "/" + pngsBefore.size() + " Kacheln)");
    LiveMap map3 = new LiveMap(mgr, st, cache, TestSupport.LOG);
    assertTrue(Files.exists(cache.resolve("survival/overworld/0/0_0.png")), "Gleiche Version: Cache bleibt");
    map2.stop();
    map3.stop();

    // ============================================================ Dimensionen & Regionen
    List<LiveMap.Dim> dl = map.dims(mgr.get("survival"));
    assertTrue(dl.size() == 2 && dl.get(0).id().equals("overworld") && dl.get(1).dir().equals("world_nether/DIM-1/region")
        && dl.get(1).kind() == RegionRenderer.Kind.CEILING, "Paper-Layout: Oberwelt + Nether: " + dl);
    List<LiveMap.Dim> dh = map.dims(mgr.get("heim"));
    assertTrue(dh.size() == 3 && dh.get(0).dir().equals("mondwelt/region") && dh.get(1).dir().equals("mondwelt/DIM-1/region")
        && dh.get(2).id().equals("twilightforest~twilight_forest") && dh.get(2).label().equals("Twilight forest"),
        "Knoten: level-name, Vanilla-Layout und Mod-Dimension: " + dh);
    Map<String, Object> rg = Json.obj(Json.parse(new String(map.handle(get("/map/api/regions", "server", "survival", "dim", "overworld"), true).body, StandardCharsets.UTF_8)));
    assertTrue(Json.arr(rg.get("regions")).size() == 2 && Boolean.FALSE.equals(rg.get("sleeping")), "Regionen-Liste (zu kleine Datei ignoriert): " + rg);
    Map<String, Object> sv = Json.obj(Json.parse(new String(map.handle(get("/map/api/servers"), true).body, StandardCharsets.UTF_8)));
    assertTrue(Json.arr(sv.get("servers")).size() == 2 && Json.write(sv).contains("\"label\":\"Nether\""), "Server-Liste mit Dimensionen");

    // ============================================================ Kacheln
    WebResponse t = map.handle(get("/map/tile/survival/overworld/0/0_0.png", "v", "1"), true);
    assertTrue(t.status == 200 && t.type.equals("image/png") && t.headers.get("Cache-Control").contains("immutable")
        && Arrays.equals(RegionRenderer.unpng(t.body, 512, 512), a), "Kachel = gemalte Region, darf gecacht werden");
    WebResponse th = map.handle(get("/map/tile/heim/twilightforest~twilight_forest/0/0_0.png"), true);
    assertTrue(th.status == 200 && Arrays.equals(RegionRenderer.unpng(th.body, 512, 512), a) && th.headers.get("Cache-Control").equals("no-cache"),
        "Kachel vom Homelab-Knoten (Mod-Dimension)");
    int[] zo = RegionRenderer.unpng(map.handle(get("/map/tile/survival/overworld/-1/-1_0.png"), true).body, 512, 512);
    assertTrue(zo[(2 / 2) * 512 + 256 + 10 / 2] == avg(a, 10, 2) && zo[2 * 512 + 2] == 0, "Übersicht -1: Region -1|0 in der rechten Hälfte");
    assertTrue(map.handle(get("/map/tile/survival/overworld/0/7_7.png"), true).status == 404, "Leere Gegend → 404");
    assertTrue(map.handle(get("/map/tile/survival/end/0/0_0.png"), true).status == 404, "Fehlende Dimension → 404");
    assertTrue(map.handle(get("/map/tile/survival/overworld/1/0_0.png"), true).status == 404, "Ungültiger Zoom → 404");
    assertTrue(map.handle(get("/map/tile/../etc/0/0_0.png"), true).status == 404, "Pfad-Tricks → 404");
    String err = null;
    try { map.handle(get("/map/api/regions", "server", "lobby", "dim", "overworld"), true); } catch (UserException e) { err = e.getMessage(); }
    assertTrue(err != null, "Server ohne Karte → Fehler");

    // Region ändert sich → Kachel und Übersichten werden neu gemalt, unveränderte nicht
    Path tile0 = cache.resolve("survival/overworld/0/0_0.png");
    Path tileM1 = cache.resolve("survival/overworld/0/-1_0.png");
    long before0 = Files.getLastModifiedTime(tile0).toMillis();
    long beforeM1 = Files.getLastModifiedTime(tileM1).toMillis();
    Thread.sleep(1100);
    Files.write(servers.resolve("survival/world/region/r.0.0.mca"), region(Map.of(0, new Object[] {2, nbt(chunk(
        (x, y, z) -> y < 64 ? "minecraft:stone" : y == 64 ? "minecraft:snow_block" : null, (x, z) -> "minecraft:plains", true, "minecraft:full"))})));
    Files.setLastModifiedTime(servers.resolve("survival/world/region/r.0.0.mca"), FileTime.fromMillis(System.currentTimeMillis()));
    map.refresh("survival");
    int[] fresh = RegionRenderer.unpng(map.handle(get("/map/tile/survival/overworld/0/0_0.png"), true).body, 512, 512);
    assertTrue(fresh[5 * 512 + 5] == (0xFF000000 | BlockColors.of("minecraft:snow_block").rgb()) && Files.getLastModifiedTime(tile0).toMillis() > before0,
        "Geänderte Region wird neu gemalt (Schnee statt Gras)");
    assertTrue(Files.getLastModifiedTime(tileM1).toMillis() == beforeM1, "Unveränderte Region bleibt aus dem Cache");
    int[] ov = RegionRenderer.unpng(map.handle(get("/map/tile/survival/overworld/-2/0_0.png"), true).body, 512, 512);
    assertTrue(ov[(5 / 4) * 512 + 5 / 4] == (0xFF000000 | BlockColors.of("minecraft:snow_block").rgb()), "Übersichtskarte zieht nach");

    // Knoten schläft: alter Stand aus dem Cache, nichts Neues malen, nicht aufwecken
    mgr.nodes().get("homelab").online = false;
    map.refresh("heim");
    Map<String, Object> rh = Json.obj(Json.parse(new String(map.handle(get("/map/api/regions", "server", "heim", "dim", "overworld"), true).body, StandardCharsets.UTF_8)));
    assertTrue(Boolean.TRUE.equals(rh.get("sleeping")) && Json.arr(rh.get("regions")).size() == 1, "Knoten schläft: Regionen aus dem Cache");
    assertTrue(map.handle(get("/map/tile/heim/overworld/0/0_0.png"), true).status == 200, "… und die Kacheln auch");
    assertTrue(map.dims(mgr.get("heim")).size() == 3, "… Dimensionen bleiben bekannt");
    mgr.nodes().get("homelab").online = true;

    // ============================================================ Spieler
    map.updatePositions("survival", Map.of("Tom", new LiveMap.Pos("Tom", 10.5, 64, -20.25, "overworld", System.currentTimeMillis()),
        "Alt", new LiveMap.Pos("Alt", 0, 0, 0, "overworld", System.currentTimeMillis() - 60_000)));
    String pj = new String(map.handle(get("/map/api/players", "server", "survival"), true).body, StandardCharsets.UTF_8);
    assertTrue(pj.contains("\"name\":\"Tom\"") && pj.contains("-20.2") && !pj.contains("Alt"), "Spielerpositionen (veraltete fallen weg): " + pj);
    SimpleCommand mapCmd = mc.mapCommands().mapCommand();
    mapCmd.execute(inv(tom, "hide"));
    assertTrue(st.mapHidden("tom") && !new String(map.handle(get("/map/api/players", "server", "survival"), true).body, StandardCharsets.UTF_8).contains("Tom"),
        "/map hide versteckt sofort");
    mapCmd.execute(inv(tom));
    assertTrue(last("Tom").contains("versteckt") && got("Tom", "http://mc.example.de:8100/map/#survival"), "/map zeigt den Link (mit Server) und den Status");
    mapCmd.execute(inv(tom, "show"));
    assertTrue(!st.mapHidden("Tom"), "/map show");
    map.setPublicUrl("https://karte.example.de", 8100);
    assertTrue(map.url().equals("https://karte.example.de/"), "MCNET_MAP_URL überschreibt die Adresse");

    // ============================================================ Öffentlicher Webserver
    int port;
    try (java.net.ServerSocket s = new java.net.ServerSocket(0)) { port = s.getLocalPort(); }
    Web pub = Web.publicMap(port, map, TestSupport.LOG);
    pub.start();
    HttpClient hc = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    String base = "http://127.0.0.1:" + port;
    HttpResponse<String> root = hc.send(HttpRequest.newBuilder(URI.create(base + "/")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> html = hc.send(HttpRequest.newBuilder(URI.create(base + "/map/")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> js = hc.send(HttpRequest.newBuilder(URI.create(base + "/map/map.js")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> dash = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/me")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> app = hc.send(HttpRequest.newBuilder(URI.create(base + "/app.js")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<String> post = hc.send(HttpRequest.newBuilder(URI.create(base + "/map/api/servers")).POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
    HttpResponse<byte[]> img = hc.send(HttpRequest.newBuilder(URI.create(base + "/map/tile/survival/nether/0/0_0.png?v=1")).build(), HttpResponse.BodyHandlers.ofByteArray());
    assertTrue(root.statusCode() == 302 && root.headers().firstValue("location").orElse("").equals("/map/"), "Öffentlich: / leitet zur Karte");
    assertTrue(html.statusCode() == 200 && html.body().contains("Live-Karte") && js.body().contains("/map/tile/")
        && html.headers().firstValue("content-security-policy").orElse("").contains("default-src 'self'"), "Öffentlich: Seite und Skript mit strenger CSP");
    assertTrue(dash.statusCode() == 404 && app.statusCode() == 404, "Öffentlich: kein Dashboard erreichbar");
    assertTrue(post.statusCode() == 405, "Öffentlich: nur lesen");
    assertTrue(img.statusCode() == 200 && img.headers().firstValue("cache-control").orElse("").contains("max-age")
        && RegionRenderer.unpng(img.body(), 512, 512)[4 * 512 + 4] == nylium, "Öffentlich: Nether-Kachel mit Cache-Header");
    pub.stop();

    // ============================================================ Ausschalten & Löschen
    mc.dispatch(florian, new String[] {"livemap", "heim", "off"});
    assertTrue(!st.hasLiveMap("heim") && !Files.exists(cache.resolve("heim")), "Karte aus → Cache gelöscht");
    mgr.lifecycle().delete("survival").get(30, TimeUnit.SECONDS);
    map.cleanup();
    assertTrue(!st.hasLiveMap("survival") && !Files.exists(cache.resolve("survival")), "Server gelöscht → Karte und Cache weg");
    map.stop();
  }

  static int avg(int[] a, int x, int z) {
    int r = 0, g = 0, b = 0, n = 0;
    for (int dz = 0; dz < 2; dz++) for (int dx = 0; dx < 2; dx++) {
      int c = a[(z + dz) * 512 + x + dx];
      if ((c >>> 24) != 0) { r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++; }
    }
    return n == 0 ? 0 : 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
  }
}
