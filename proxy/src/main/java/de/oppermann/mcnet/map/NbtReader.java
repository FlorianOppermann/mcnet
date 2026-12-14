package de.oppermann.mcnet.map;

import de.oppermann.mcnet.common.I18n;
import java.io.DataInput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kleiner NBT-Leser (Minecrafts Binärformat) für die Live-Karte.
 * Compounds werden zu Map, Listen zu List, Zahlen zu Byte/Short/Integer/Long/Float/Double,
 * Arrays zu byte[]/int[]/long[]. Auf oberster Ebene lassen sich Schlüssel überspringen,
 * damit Entities, Block-Entities, Strukturen usw. gar nicht erst im Speicher landen.
 */
final class NbtReader {

  static final int END = 0;
  static final int BYTE = 1;
  static final int SHORT = 2;
  static final int INT = 3;
  static final int LONG = 4;
  static final int FLOAT = 5;
  static final int DOUBLE = 6;
  static final int BYTE_ARRAY = 7;
  static final int STRING = 8;
  static final int LIST = 9;
  static final int COMPOUND = 10;
  static final int INT_ARRAY = 11;
  static final int LONG_ARRAY = 12;

  private static final int MAX_DEPTH = 64;
  private static final int MAX_ARRAY = 1 << 24;

  private NbtReader() {
  }

  /** Liest ein benanntes Root-Compound; keep = nur diese Schlüssel (null = alle). */
  static Map<String, Object> readRoot(DataInput in, Set<String> keep) throws IOException {
    int type = in.readUnsignedByte();
    if (type != COMPOUND) {
      throw new IOException(I18n.tr("nbtreader.nbt_root_ist_kein_compound", "type", type));
    }
    in.readUTF(); // Name, meist leer
    return compound(in, 0, keep);
  }

  private static Map<String, Object> compound(DataInput in, int depth, Set<String> keep) throws IOException {
    if (depth > MAX_DEPTH) {
      throw new IOException(I18n.tr("nbtreader.nbt_zu_tief_verschachtelt"));
    }
    Map<String, Object> m = new HashMap<>();
    while (true) {
      int type = in.readUnsignedByte();
      if (type == END) {
        return m;
      }
      String name = in.readUTF();
      if (keep != null && !keep.contains(name)) {
        skip(in, type, depth + 1);
      } else {
        m.put(name, value(in, type, depth + 1));
      }
    }
  }

  private static Object value(DataInput in, int type, int depth) throws IOException {
    return switch (type) {
      case BYTE -> in.readByte();
      case SHORT -> in.readShort();
      case INT -> in.readInt();
      case LONG -> in.readLong();
      case FLOAT -> in.readFloat();
      case DOUBLE -> in.readDouble();
      case BYTE_ARRAY -> {
        byte[] b = new byte[len(in)];
        in.readFully(b);
        yield b;
      }
      case STRING -> in.readUTF();
      case LIST -> {
        int et = in.readUnsignedByte();
        int n = len(in);
        List<Object> l = new ArrayList<>(Math.min(n, 4096));
        for (int i = 0; i < n; i++) {
          l.add(value(in, et, depth + 1));
        }
        yield l;
      }
      case COMPOUND -> compound(in, depth, null);
      case INT_ARRAY -> {
        int[] a = new int[len(in)];
        for (int i = 0; i < a.length; i++) {
          a[i] = in.readInt();
        }
        yield a;
      }
      case LONG_ARRAY -> {
        long[] a = new long[len(in)];
        for (int i = 0; i < a.length; i++) {
          a[i] = in.readLong();
        }
        yield a;
      }
      default -> throw new IOException(I18n.tr("nbtreader.nbt_unbekannter_typ", "type", type));
    };
  }

  private static void skip(DataInput in, int type, int depth) throws IOException {
    if (depth > MAX_DEPTH) {
      throw new IOException(I18n.tr("nbtreader.nbt_zu_tief_verschachtelt"));
    }
    switch (type) {
      case BYTE -> in.skipBytes(1);
      case SHORT -> in.skipBytes(2);
      case INT, FLOAT -> in.skipBytes(4);
      case LONG, DOUBLE -> in.skipBytes(8);
      case BYTE_ARRAY -> skipFully(in, len(in));
      case STRING -> skipFully(in, in.readUnsignedShort());
      case LIST -> {
        int et = in.readUnsignedByte();
        int n = len(in);
        for (int i = 0; i < n; i++) {
          skip(in, et, depth + 1);
        }
      }
      case COMPOUND -> {
        while (true) {
          int t = in.readUnsignedByte();
          if (t == END) {
            return;
          }
          skipFully(in, in.readUnsignedShort());
          skip(in, t, depth + 1);
        }
      }
      case INT_ARRAY -> skipFully(in, len(in) * 4L);
      case LONG_ARRAY -> skipFully(in, len(in) * 8L);
      default -> throw new IOException(I18n.tr("nbtreader.nbt_unbekannter_typ", "type", type));
    }
  }

  private static int len(DataInput in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > MAX_ARRAY) {
      throw new IOException(I18n.tr("nbtreader.nbt_ungueltige_laenge", "n", n));
    }
    return n;
  }

  private static void skipFully(DataInput in, long n) throws IOException {
    while (n > 0) {
      int s = in.skipBytes((int) Math.min(n, Integer.MAX_VALUE));
      if (s <= 0) {
        in.readByte(); // wirft EOFException am Ende
        s = 1;
      }
      n -= s;
    }
  }

  // ---------------------------------------------------------------- Zugriff

  @SuppressWarnings("unchecked")
  static Map<String, Object> obj(Object o) {
    return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
  }

  @SuppressWarnings("unchecked")
  static List<Object> list(Object o) {
    return o instanceof List<?> l ? (List<Object>) l : List.of();
  }

  static int num(Object o, int def) {
    return o instanceof Number n ? n.intValue() : def;
  }

  static String str(Object o) {
    return o instanceof String s ? s : null;
  }
}
