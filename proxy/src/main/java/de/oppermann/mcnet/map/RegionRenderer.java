package de.oppermann.mcnet.map;

import de.oppermann.mcnet.common.I18n;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Malt eine Region-Datei (r.X.Z.mca, 32×32 Chunks = 512×512 Blöcke) als Draufsicht:
 * oberster sichtbarer Block pro Spalte, Biom-Tönung, Höhen-Schattierung, Wassertiefe.
 * Unterstützt das Chunk-Format ab Minecraft 1.18 (DataVersion 2860).
 */
public final class RegionRenderer {

  static final int SIZE = 512;
  /** Erhöhen, wenn sich das Aussehen ändert – dann wird der Kachel-Cache verworfen. */
  public static final int VERSION = 3;
  static final int MIN_DATA_VERSION = 2860;

  /** SURFACE: von oben (Oberwelt, End, Mod-Dimensionen); CEILING: unter der Decke (Nether). */
  public enum Kind { SURFACE, CEILING }

  /** Ergebnis: ARGB-Pixel und wie viele Chunks gemalt bzw. übersprungen wurden. */
  public record Result(int[] argb, int chunks, int skippedOld, int errors, int parsed, int dataVersion, Map<String, Integer> skipped) {
    Result(int[] argb, int chunks, int skippedOld, int errors) {
      this(argb, chunks, skippedOld, errors, chunks, 0, Map.of());
    }

    /** Kurzfassung der übersprungenen Chunks für die Diagnose, z. B. "noise 120, features 30". */
    public String skippedText() {
      return skipped.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(4)
          .map(e -> e.getKey() + " " + e.getValue()).collect(java.util.stream.Collectors.joining(", "));
    }
  }

  private static final Set<String> KEEP = Set.of("sections", "Heightmaps", "yPos", "Status", "DataVersion");

  private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

  private RegionRenderer() {
  }

  /** Eine Region malen. Kaputte oder alte Chunks bleiben durchsichtig. */
  public static Result renderRegion(byte[] mca, Kind kind) {
    int[] argb = new int[SIZE * SIZE];
    int[] height = new int[SIZE * SIZE];
    boolean[] flat = new boolean[SIZE * SIZE]; // Wasser: keine Höhen-Schattierung
    Arrays.fill(height, Integer.MIN_VALUE);
    int chunks = 0;
    int old = 0;
    int errors = 0;
    int parsed = 0;
    int maxDv = 0;
    Map<String, Integer> skipped = new java.util.TreeMap<>();
    if (mca == null || mca.length < 8192) {
      return new Result(argb, 0, 0, 0);
    }
    for (int i = 0; i < 1024; i++) {
      int loc = ((mca[i * 4] & 0xFF) << 16) | ((mca[i * 4 + 1] & 0xFF) << 8) | (mca[i * 4 + 2] & 0xFF);
      if (loc == 0) {
        continue;
      }
      long off = (long) loc * 4096;
      if (off + 5 > mca.length) {
        continue; // Datei wird gerade geschrieben
      }
      try {
        int len = ByteBuffer.wrap(mca, (int) off, 4).getInt();
        int comp = mca[(int) off + 4] & 0xFF;
        if (len <= 1 || off + 4 + len > mca.length) {
          continue;
        }
        InputStream raw = new ByteArrayInputStream(mca, (int) off + 5, len - 1);
        InputStream in = switch (comp) {
          case 1 -> new GZIPInputStream(raw);
          case 2 -> new InflaterInputStream(raw);
          case 3 -> raw;
          case 4 -> new ByteArrayInputStream(lz4Block(mca, (int) off + 5, len - 1));
          default -> null; // 128+ = ausgelagert (sehr große Chunks) – überspringen
        };
        if (in == null) {
          skipped.merge(comp >= 128 ? "ausgelagert" : "Kompression " + comp, 1, Integer::sum);
          continue;
        }
        Map<String, Object> root;
        try (DataInputStream d = new DataInputStream(new BufferedInputStream(in, 16384))) {
          root = NbtReader.readRoot(d, KEEP);
        }
        int dv = NbtReader.num(root.get("DataVersion"), 0);
        if (dv < MIN_DATA_VERSION) {
          old++;
          continue;
        }
        maxDv = Math.max(maxDv, dv);
        String status = NbtReader.str(root.get("Status"));
        if (status != null && !status.endsWith("full")) {
          skipped.merge(status.replace("minecraft:", ""), 1, Integer::sum);
          continue; // noch nicht fertig generiert
        }
        parsed++;
        if (chunk(root, kind, (i & 31) * 16, (i >> 5) * 16, argb, height, flat)) {
          chunks++;
        }
      } catch (IOException | RuntimeException e) {
        errors++;
      }
    }
    shade(argb, height, flat);
    return new Result(argb, chunks, old, errors, parsed, maxDv, skipped);
  }

  /**
   * LZ4-Kompression der Region-Dateien (region-file-compression=lz4): Format von lz4-java
   * ("LZ4Block"-Blöcke, jeweils roh oder LZ4-komprimiert).
   */
  public static byte[] lz4Block(byte[] src, int pos, int len) throws IOException {
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(len * 4);
    int end = pos + len;
    byte[] magic = "LZ4Block".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    while (pos + 21 <= end) {
      for (int i = 0; i < 8; i++) {
        if (src[pos + i] != magic[i]) {
          throw new IOException(I18n.tr("regionrenderer.kein_lz4_block"));
        }
      }
      int token = src[pos + 8] & 0xFF;
      ByteBuffer h = ByteBuffer.wrap(src, pos + 9, 12).order(java.nio.ByteOrder.LITTLE_ENDIAN);
      int clen = h.getInt();
      int dlen = h.getInt();
      pos += 21;
      if (dlen == 0) {
        break; // Endmarke
      }
      if (clen < 0 || dlen < 0 || dlen > 64 << 20 || pos + clen > end) {
        throw new IOException("LZ4-Block kaputt");
      }
      int method = token & 0xF0;
      if (method == 0x10) {
        out.write(src, pos, clen);
      } else if (method == 0x20) {
        out.write(lz4Raw(src, pos, clen, dlen));
      } else {
        throw new IOException("LZ4-Methode " + method);
      }
      pos += clen;
    }
    return out.toByteArray();
  }

  /** Ein roher LZ4-Block (Literale + Rückverweise). */
  static byte[] lz4Raw(byte[] src, int pos, int len, int dlen) throws IOException {
    byte[] dst = new byte[dlen];
    int d = 0;
    int end = pos + len;
    while (pos < end) {
      int token = src[pos++] & 0xFF;
      int lit = token >>> 4;
      if (lit == 15) {
        int b;
        do {
          b = src[pos++] & 0xFF;
          lit += b;
        } while (b == 255);
      }
      if (pos + lit > end || d + lit > dlen) {
        throw new IOException(I18n.tr("regionrenderer.lz4_literale_zu_lang"));
      }
      System.arraycopy(src, pos, dst, d, lit);
      pos += lit;
      d += lit;
      if (pos >= end) {
        break; // letzte Sequenz hat keinen Rückverweis
      }
      int offset = (src[pos] & 0xFF) | ((src[pos + 1] & 0xFF) << 8);
      pos += 2;
      int ml = token & 0xF;
      if (ml == 15) {
        int b;
        do {
          b = src[pos++] & 0xFF;
          ml += b;
        } while (b == 255);
      }
      ml += 4;
      if (offset == 0 || offset > d || d + ml > dlen) {
        throw new IOException(I18n.tr("regionrenderer.lz4_ungueltiger_rueckverweis"));
      }
      for (int i = 0; i < ml; i++, d++) {
        dst[d] = dst[d - offset];
      }
    }
    if (d != dlen) {
      throw new IOException(I18n.tr("regionrenderer.lz4_falsche_laenge"));
    }
    return dst;
  }

  /**
   * Paletten-Eintrag → Blockname und waterlogged. Bis 26.2: {Name, Properties}; ab 26.3 entweder nur der
   * Name als Text oder {"": Name, properties}.
   */
  public static BlockColors.Info paletteEntry(Object o) {
    if (o instanceof String name) {
      return BlockColors.of(name);
    }
    Map<String, Object> e = NbtReader.obj(o);
    String name = NbtReader.str(e.get("Name"));
    if (name == null) {
      name = NbtReader.str(e.get(""));
    }
    if (name == null) {
      name = NbtReader.str(e.get("id"));
    }
    BlockColors.Info info = BlockColors.of(name);
    Object props = e.containsKey("Properties") ? e.get("Properties") : e.get("properties");
    if (info.invisible() && "true".equals(String.valueOf(NbtReader.obj(props).get("waterlogged")))) {
      info = BlockColors.of("minecraft:water");
    }
    return info;
  }

  // ---------------------------------------------------------------- Chunk

  /** Eine Sektion (16×16×16) mit aufgelöster Palette. */
  private static final class Sec {
    BlockColors.Info[] pal;
    long[] data;
    int bits;
    int perLong;
    BlockColors.Biome[] bpal;
    long[] bdata;
    int bbits;
    int bperLong;

    BlockColors.Info block(int x, int y, int z) {
      if (data == null) {
        return pal[0];
      }
      int idx = (y << 8) | (z << 4) | x;
      int w = idx / perLong;
      if (w >= data.length) {
        return pal[0];
      }
      int v = (int) ((data[w] >>> ((idx % perLong) * bits)) & ((1L << bits) - 1));
      return v < pal.length ? pal[v] : pal[0];
    }

    BlockColors.Biome biome(int x, int y, int z) {
      if (bpal == null || bpal.length == 0) {
        return BlockColors.PLAINS;
      }
      if (bdata == null) {
        return bpal[0];
      }
      int idx = ((y >> 2) << 4) | ((z >> 2) << 2) | (x >> 2);
      int w = idx / bperLong;
      if (w >= bdata.length) {
        return bpal[0];
      }
      int v = (int) ((bdata[w] >>> ((idx % bperLong) * bbits)) & ((1L << bbits) - 1));
      return v < bpal.length ? bpal[v] : bpal[0];
    }
  }

  /**
   * Gepackte Daten: bis 26.2 ein Long-Array, ab 26.3 (DataVersion 5009) ein Byte-Array mit denselben
   * Longs (Big Endian). Liefert in beiden Fällen long[] oder null.
   */
  static long[] longs(Object o) {
    if (o instanceof long[] l) {
      return l;
    }
    if (o instanceof byte[] b && b.length >= 8) {
      long[] out = new long[b.length / 8];
      ByteBuffer.wrap(b).asLongBuffer().get(out);
      return out;
    }
    if (o instanceof int[] ints && ints.length >= 2) {
      long[] out = new long[ints.length / 2];
      for (int i = 0; i < out.length; i++) {
        out[i] = ((long) ints[2 * i] << 32) | (ints[2 * i + 1] & 0xFFFFFFFFL);
      }
      return out;
    }
    return null;
  }

  /** Bits pro Eintrag aus der Länge der Daten (n Einträge, ohne Überlauf über Long-Grenzen). */
  public static int bitsFor(int entries, int longCount, int fallback) {
    for (int bits = 1; bits <= 32; bits++) {
      int per = 64 / bits;
      if ((entries + per - 1) / per == longCount) {
        // mehrere Bit-Breiten können dieselbe Länge ergeben – dann die zur Palette passende nehmen
        if (fallback >= bits) {
          int perF = 64 / fallback;
          if ((entries + perF - 1) / perF == longCount) {
            return fallback;
          }
        }
        return bits;
      }
    }
    return fallback;
  }

  public static int ceilLog2(int n) {
    return n <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(n - 1);
  }

  private static boolean chunk(Map<String, Object> root, Kind kind, int baseX, int baseZ, int[] argb, int[] height,
      boolean[] flat) {
    List<Object> sections = NbtReader.list(root.get("sections"));
    if (sections.isEmpty()) {
      return false;
    }
    int minSec = Integer.MAX_VALUE;
    int maxSec = Integer.MIN_VALUE;
    for (Object o : sections) {
      int y = NbtReader.num(NbtReader.obj(o).get("Y"), 0);
      minSec = Math.min(minSec, y);
      maxSec = Math.max(maxSec, y);
    }
    Sec[] secs = new Sec[maxSec - minSec + 1];
    for (Object o : sections) {
      Map<String, Object> s = NbtReader.obj(o);
      Map<String, Object> bs = NbtReader.obj(s.get("block_states"));
      List<Object> pal = NbtReader.list(bs.get("palette"));
      if (pal.isEmpty()) {
        continue; // nur Licht-Daten
      }
      Sec sec = new Sec();
      sec.pal = new BlockColors.Info[pal.size()];
      boolean allAir = true;
      for (int i = 0; i < pal.size(); i++) {
        BlockColors.Info info = paletteEntry(pal.get(i));
        sec.pal[i] = info;
        allAir &= info.invisible() && !info.water();
      }
      if (allAir && pal.size() == 1) {
        continue; // reine Luft: Sektion gar nicht erst anlegen
      }
      long[] d = pal.size() > 1 ? longs(bs.get("data")) : null;
      if (d != null) {
        sec.data = d;
        sec.bits = bitsFor(4096, d.length, Math.max(4, ceilLog2(pal.size())));
        sec.perLong = 64 / sec.bits;
      }
      Map<String, Object> bi = NbtReader.obj(s.get("biomes"));
      List<Object> bpal = NbtReader.list(bi.get("palette"));
      sec.bpal = new BlockColors.Biome[bpal.size()];
      for (int i = 0; i < bpal.size(); i++) {
        sec.bpal[i] = BlockColors.biome(NbtReader.str(bpal.get(i)));
      }
      long[] bd = bpal.size() > 1 ? longs(bi.get("data")) : null;
      if (bd != null) {
        sec.bdata = bd;
        sec.bbits = bitsFor(64, bd.length, ceilLog2(bpal.size()));
        sec.bperLong = 64 / sec.bbits;
      }
      secs[NbtReader.num(s.get("Y"), 0) - minSec] = sec;
    }
    int minY = minSec * 16;
    int maxY = maxSec * 16 + 15;
    // Höhenkarte nur als Abkürzung und nur im bekannten Format (bis 26.2) – sonst einfach von oben suchen
    boolean hmKnown = NbtReader.num(root.get("DataVersion"), 0) < 5009;
    long[] hm = kind == Kind.SURFACE && hmKnown ? longs(NbtReader.obj(root.get("Heightmaps")).get("WORLD_SURFACE")) : null;
    int hmBits = hm == null || hm.length == 0 ? 0 : bitsFor(256, hm.length, 9);
    if (hmBits < 8 || hmBits > 12) {
      hmBits = 0; // unbekanntes Format: lieber von oben suchen
    }
    int hmPer = hmBits == 0 ? 0 : 64 / hmBits;
    int hmMinY = NbtReader.num(root.get("yPos"), minSec) * 16;
    boolean any = false;
    for (int z = 0; z < 16; z++) {
      for (int x = 0; x < 16; x++) {
        int start = maxY;
        if (kind == Kind.CEILING) {
          start = Math.min(maxY, 126);
        } else if (hmBits > 0) {
          int idx = z * 16 + x;
          int v = (int) ((hm[idx / hmPer] >>> ((idx % hmPer) * hmBits)) & ((1L << hmBits) - 1));
          start = Math.min(maxY, hmMinY + v - 1 + 1); // +1: zur Sicherheit eine Ebene höher anfangen
        }
        for (int attempt = 0; attempt < 2; attempt++) {
          if (attempt == 1) {
            if (start >= maxY || kind == Kind.CEILING) {
              break;
            }
            start = maxY; // Höhenkarte passte nicht: von ganz oben suchen
          }
          int y = start;
          if (kind == Kind.CEILING) {
            // erst durch die Decke (Grundgestein, Netherrack) bis zur ersten Luft, dann bis zum Boden
            while (y >= minY && !info(secs, minSec, x, y, z).invisible()) {
              y--;
            }
          }
          BlockColors.Info top = null;
          int waterTop = Integer.MIN_VALUE;
          int depth = 0;
          for (; y >= minY; y--) {
            BlockColors.Info b = info(secs, minSec, x, y, z);
            if (b.water()) {
              if (waterTop == Integer.MIN_VALUE) {
                waterTop = y;
              }
              if (++depth > 32) {
                break;
              }
              continue;
            }
            if (b.invisible()) {
              if (waterTop != Integer.MIN_VALUE) {
                break; // Luft unter Wasser (Höhle): Boden nicht mehr suchen
              }
              continue;
            }
            top = b;
            break;
          }
          int p = (baseZ + z) * SIZE + baseX + x;
          if (waterTop != Integer.MIN_VALUE) {
            Sec ws = sec(secs, minSec, waterTop);
            int tint = ws == null ? 0x3F76E4 : ws.biome(x, waterTop & 15, z).water();
            // halb Textur-Farbe, halb Biom-Farbe: kräftiger als die graue Wasser-Textur allein
            int water = BlockColors.mix(BlockColors.tint(0xB0B0B0, tint), tint, 0.5);
            int floor = top == null ? BlockColors.darken(water, 0.6) : color(top, secs, minSec, x, y, z);
            double alpha = Math.min(0.94, 0.7 + depth * 0.04);
            argb[p] = 0xFF000000 | BlockColors.darken(BlockColors.mix(floor, water, alpha), 1.0 - Math.min(0.25, depth * 0.012));
            height[p] = waterTop;
            flat[p] = true;
            any = true;
            break;
          } else if (top != null) {
            argb[p] = 0xFF000000 | color(top, secs, minSec, x, y, z);
            height[p] = y;
            any = true;
            break;
          }
        }
      }
    }
    return any;
  }

  private static Sec sec(Sec[] secs, int minSec, int y) {
    int i = (y >> 4) - minSec;
    return i < 0 || i >= secs.length ? null : secs[i];
  }

  private static BlockColors.Info info(Sec[] secs, int minSec, int x, int y, int z) {
    Sec s = sec(secs, minSec, y);
    return s == null ? BlockColors.AIR : s.block(x, y & 15, z);
  }

  private static int color(BlockColors.Info b, Sec[] secs, int minSec, int x, int y, int z) {
    if ((b.flags() & (BlockColors.TINT_GRASS | BlockColors.TINT_FOLIAGE)) == 0) {
      return b.rgb();
    }
    Sec s = sec(secs, minSec, y);
    BlockColors.Biome bio = s == null ? BlockColors.PLAINS : s.biome(x, y & 15, z);
    return BlockColors.tint(b.rgb(), (b.flags() & BlockColors.TINT_GRASS) != 0 ? bio.grass() : bio.foliage());
  }

  /** Höhen-Schattierung wie auf Minecraft-Karten: höher als der Nachbar im Norden = heller. */
  private static void shade(int[] argb, int[] height, boolean[] flat) {
    for (int z = SIZE - 1; z >= 1; z--) {
      for (int x = 0; x < SIZE; x++) {
        int p = z * SIZE + x;
        int n = p - SIZE;
        if (argb[p] == 0 || flat[p] || height[n] == Integer.MIN_VALUE) {
          continue;
        }
        int d = height[p] - height[n];
        double f = d > 0 ? (d > 2 ? 1.14 : 1.07) : d < 0 ? (d < -2 ? 0.78 : 0.87) : 1.0;
        if (f != 1.0) {
          argb[p] = 0xFF000000 | BlockColors.darken(argb[p] & 0xFFFFFF, f);
        }
      }
    }
  }

  /** Vier Kacheln (nw, ne, sw, se; je 512², dürfen null sein) zu einer halb so großen Ansicht. */
  public static int[] downscale(int[] nw, int[] ne, int[] sw, int[] se) {
    int[] out = new int[SIZE * SIZE];
    int[][] q = {nw, ne, sw, se};
    int half = SIZE / 2;
    for (int oz = 0; oz < SIZE; oz++) {
      for (int ox = 0; ox < SIZE; ox++) {
        int[] src = q[(oz >= half ? 2 : 0) + (ox >= half ? 1 : 0)];
        if (src == null) {
          continue;
        }
        int sx = (ox % half) * 2;
        int sz = (oz % half) * 2;
        int r = 0;
        int g = 0;
        int b = 0;
        int n = 0;
        for (int dz = 0; dz < 2; dz++) {
          for (int dx = 0; dx < 2; dx++) {
            int c = src[(sz + dz) * SIZE + sx + dx];
            if ((c >>> 24) != 0) {
              r += (c >> 16) & 0xFF;
              g += (c >> 8) & 0xFF;
              b += c & 0xFF;
              n++;
            }
          }
        }
        if (n > 0) {
          out[oz * SIZE + ox] = 0xFF000000 | (r / n) << 16 | (g / n) << 8 | (b / n);
        }
      }
    }
    return out;
  }

  // ================================================================ PNG (ohne java.desktop)

  /** RGBA-PNG, Filter "Up" (gut für Karten). */
  public static byte[] png(int[] argb, int w, int h) {
    byte[] raw = new byte[h * (1 + w * 4)];
    int o = 0;
    for (int y = 0; y < h; y++) {
      raw[o++] = 2; // Up
      for (int x = 0; x < w; x++) {
        int c = argb[y * w + x];
        int up = y == 0 ? 0 : argb[(y - 1) * w + x];
        if ((c >>> 24) == 0) {
          c = 0;
        }
        if ((up >>> 24) == 0) {
          up = 0;
        }
        raw[o++] = (byte) (((c >> 16) & 0xFF) - ((up >> 16) & 0xFF));
        raw[o++] = (byte) (((c >> 8) & 0xFF) - ((up >> 8) & 0xFF));
        raw[o++] = (byte) ((c & 0xFF) - (up & 0xFF));
        raw[o++] = (byte) (((c >>> 24) & 0xFF) - ((up >>> 24) & 0xFF));
      }
    }
    Deflater def = new Deflater(6);
    def.setInput(raw);
    def.finish();
    ByteArrayOutputStream z = new ByteArrayOutputStream(raw.length / 4);
    byte[] buf = new byte[65536];
    while (!def.finished()) {
      z.write(buf, 0, def.deflate(buf));
    }
    def.end();
    ByteArrayOutputStream out = new ByteArrayOutputStream(z.size() + 64);
    out.writeBytes(SIGNATURE);
    ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(w).putInt(h).put((byte) 8).put((byte) 6).put((byte) 0)
        .put((byte) 0).put((byte) 0);
    chunk(out, "IHDR", ihdr.array());
    chunk(out, "IDAT", z.toByteArray());
    chunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
    byte[] t = type.getBytes(StandardCharsets.US_ASCII);
    out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
    out.writeBytes(t);
    out.writeBytes(data);
    CRC32 crc = new CRC32();
    crc.update(t);
    crc.update(data);
    out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
  }

  /** Liest RGBA-PNGs (8 Bit, ohne Interlace) – reicht für die eigenen Kacheln. */
  public static int[] unpng(byte[] png, int w, int h) throws IOException {
    if (png.length < 8 || !Arrays.equals(Arrays.copyOf(png, 8), SIGNATURE)) {
      throw new IOException(I18n.tr("regionrenderer.kein_png"));
    }
    ByteBuffer bb = ByteBuffer.wrap(png, 8, png.length - 8);
    ByteArrayOutputStream idat = new ByteArrayOutputStream();
    while (bb.remaining() >= 12) {
      int len = bb.getInt();
      byte[] t = new byte[4];
      bb.get(t);
      String type = new String(t, StandardCharsets.US_ASCII);
      if (len < 0 || len > bb.remaining() - 4) {
        throw new IOException("PNG kaputt");
      }
      byte[] data = new byte[len];
      bb.get(data);
      bb.getInt(); // CRC
      if (type.equals("IHDR")) {
        ByteBuffer d = ByteBuffer.wrap(data);
        if (d.getInt() != w || d.getInt() != h || d.get() != 8 || d.get() != 6) {
          throw new IOException(I18n.tr("regionrenderer.png_format_passt_nicht"));
        }
      } else if (type.equals("IDAT")) {
        idat.writeBytes(data);
      } else if (type.equals("IEND")) {
        break;
      }
    }
    int stride = w * 4;
    byte[] raw = new byte[h * (stride + 1)];
    Inflater inf = new Inflater();
    inf.setInput(idat.toByteArray());
    try {
      int n = 0;
      while (n < raw.length && !inf.finished()) {
        int r = inf.inflate(raw, n, raw.length - n);
        if (r == 0 && (inf.needsInput() || inf.needsDictionary())) {
          break;
        }
        n += r;
      }
    } catch (java.util.zip.DataFormatException e) {
      throw new IOException("PNG kaputt");
    } finally {
      inf.end();
    }
    int[] out = new int[w * h];
    byte[] prev = new byte[stride];
    byte[] cur = new byte[stride];
    for (int y = 0; y < h; y++) {
      int f = raw[y * (stride + 1)] & 0xFF;
      System.arraycopy(raw, y * (stride + 1) + 1, cur, 0, stride);
      for (int i = 0; i < stride; i++) {
        int a = i >= 4 ? cur[i - 4] & 0xFF : 0;
        int b = prev[i] & 0xFF;
        int c = i >= 4 ? prev[i - 4] & 0xFF : 0;
        int add = switch (f) {
          case 1 -> a;
          case 2 -> b;
          case 3 -> (a + b) / 2;
          case 4 -> {
            int pp = a + b - c;
            int pa = Math.abs(pp - a);
            int pb = Math.abs(pp - b);
            int pc = Math.abs(pp - c);
            yield pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
          }
          default -> 0;
        };
        cur[i] = (byte) (cur[i] + add);
      }
      for (int x = 0; x < w; x++) {
        int i = x * 4;
        out[y * w + x] = (cur[i + 3] & 0xFF) << 24 | (cur[i] & 0xFF) << 16 | (cur[i + 1] & 0xFF) << 8 | (cur[i + 2] & 0xFF);
      }
      byte[] t = prev;
      prev = cur;
      cur = t;
    }
    return out;
  }
}
