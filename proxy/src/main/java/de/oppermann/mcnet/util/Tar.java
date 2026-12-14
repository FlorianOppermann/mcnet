package de.oppermann.mcnet.util;

import de.oppermann.mcnet.common.I18n;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Minimales Tar (ustar + PAX für lange Namen) – so tauscht mcnet Dateien über die
 * Docker-API (/containers/{id}/archive) mit entfernten Knoten aus.
 */
public final class Tar {

  private Tar() {
  }

  // ---------------------------------------------------------------- schreiben

  public static final class Writer implements AutoCloseable {
    private final OutputStream out;

    public Writer(OutputStream out) {
      this.out = out;
    }

    public void dir(String name) throws IOException {
      header(name.endsWith("/") ? name : name + "/", 0, '5', 0755);
    }

    public void file(String name, long size, InputStream data) throws IOException {
      header(name, size, '0', 0644);
      long n = data.transferTo(out);
      if (n != size) {
        throw new IOException(I18n.tr("tar.groesse_von_hat_sich_geaendert", "name", name, "n", n, "size", size));
      }
      pad(size);
    }

    public void file(String name, byte[] data) throws IOException {
      header(name, data.length, '0', 0644);
      out.write(data);
      pad(data.length);
    }

    /** Ganzen Ordner (Inhalt) unter prefix/ schreiben. Symlinks werden übersprungen. */
    public void tree(Path root, String prefix) throws IOException {
      List<Path> all;
      try (Stream<Path> walk = Files.walk(root)) {
        all = walk.filter(p -> !p.equals(root))
            .filter(p -> !Files.isSymbolicLink(p))
            .sorted(Comparator.comparing(Path::toString)).toList();
      }
      String pre = prefix == null || prefix.isEmpty() ? "" : (prefix.endsWith("/") ? prefix : prefix + "/");
      for (Path p : all) {
        String rel = pre + root.relativize(p).toString().replace('\\', '/');
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
          dir(rel);
        } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
          try (InputStream in = Files.newInputStream(p)) {
            file(rel, Files.size(p), in);
          }
        }
      }
    }

    private void pad(long size) throws IOException {
      int rest = (int) (size % 512);
      if (rest != 0) {
        out.write(new byte[512 - rest]);
      }
    }

    private void header(String name, long size, char type, int mode) throws IOException {
      byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
      if (nameBytes.length > 99) {
        // PAX-Header mit dem langen Pfad vorweg
        String rec = " path=" + name + "\n";
        int len = rec.getBytes(StandardCharsets.UTF_8).length;
        int total = len + Integer.toString(len).length();
        if (Integer.toString(total).length() != Integer.toString(len).length()) {
          total++;
        }
        byte[] pax = (total + rec).getBytes(StandardCharsets.UTF_8);
        rawHeader("PaxHeader", pax.length, 'x', 0644);
        out.write(pax);
        pad(pax.length);
        String shortName = "long/" + Integer.toHexString(name.hashCode());
        rawHeader(shortName, size, type, mode);
      } else {
        rawHeader(name, size, type, mode);
      }
    }

    private void rawHeader(String name, long size, char type, int mode) throws IOException {
      byte[] h = new byte[512];
      put(h, 0, 100, name.getBytes(StandardCharsets.UTF_8));
      octal(h, 100, 8, mode);
      octal(h, 108, 8, 1000); // uid: der Minecraft-Container läuft als 1000
      octal(h, 116, 8, 1000); // gid
      octal(h, 124, 12, size);
      octal(h, 136, 12, System.currentTimeMillis() / 1000);
      for (int i = 148; i < 156; i++) {
        h[i] = ' ';
      }
      h[156] = (byte) type;
      put(h, 257, 6, "ustar\0".getBytes(StandardCharsets.US_ASCII));
      put(h, 263, 2, "00".getBytes(StandardCharsets.US_ASCII));
      long sum = 0;
      for (byte b : h) {
        sum += b & 0xff;
      }
      octal(h, 148, 7, sum);
      h[155] = ' ';
      out.write(h);
    }

    private static void put(byte[] h, int off, int len, byte[] v) {
      System.arraycopy(v, 0, h, off, Math.min(len, v.length));
    }

    private static void octal(byte[] h, int off, int len, long v) {
      String s = Long.toOctalString(v);
      while (s.length() < len - 1) {
        s = "0" + s;
      }
      put(h, off, len - 1, s.getBytes(StandardCharsets.US_ASCII));
    }

    @Override
    public void close() throws IOException {
      out.write(new byte[1024]);
      out.flush();
    }
  }

  // ---------------------------------------------------------------- lesen

  public record Entry(String name, long size, boolean dir, boolean file) {
  }

  public interface Visitor {
    /** data liefert genau size Bytes (nur bei Dateien); nicht gelesene Bytes werden übersprungen. */
    void visit(Entry e, InputStream data) throws IOException;
  }

  public static void read(InputStream in, Visitor v) throws IOException {
    String paxPath = null;
    String gnuLong = null;
    byte[] h = new byte[512];
    while (true) {
      if (!readFully(in, h)) {
        return;
      }
      if (isZero(h)) {
        return;
      }
      String name = cstr(h, 0, 100);
      String prefix = cstr(h, 345, 155);
      if (!prefix.isEmpty() && h[257] == 'u') {
        name = prefix + "/" + name;
      }
      long size = parseOctal(h, 124, 12);
      char type = (char) (h[156] == 0 ? '0' : h[156]);
      if (type == 'x' || type == 'L') {
        byte[] data = in.readNBytes((int) size);
        skip(in, pad(size));
        String text = new String(data, StandardCharsets.UTF_8);
        if (type == 'L') {
          gnuLong = text.replace("\0", "");
        } else {
          for (String rec : text.split("\n")) {
            int sp = rec.indexOf(' ');
            if (sp > 0 && rec.startsWith("path=", sp + 1)) {
              paxPath = rec.substring(sp + 6);
            }
          }
        }
        continue;
      }
      if (type == 'g') {
        skip(in, size + pad(size));
        continue;
      }
      if (paxPath != null) {
        name = paxPath;
      } else if (gnuLong != null) {
        name = gnuLong;
      }
      paxPath = null;
      gnuLong = null;
      boolean dir = type == '5';
      boolean file = type == '0' || type == '7';
      BoundedStream data = new BoundedStream(in, file ? size : 0);
      v.visit(new Entry(name, size, dir, file), data);
      data.drain();
      if (!file) {
        skip(in, size);
      }
      skip(in, pad(size));
    }
  }

  /** Entpackt in target; filter bekommt den relativen Pfad (ohne führendes strip-Präfix). */
  public static List<String> extract(InputStream in, Path target, String strip, Predicate<String> filter)
      throws IOException {
    Path root = target.toAbsolutePath().normalize();
    List<String> written = new ArrayList<>();
    read(in, (e, data) -> {
      String n = e.name().replace('\\', '/');
      if (strip != null && !strip.isEmpty()) {
        if (!n.startsWith(strip)) {
          return;
        }
        n = n.substring(strip.length());
      }
      while (n.startsWith("/") || n.startsWith("./")) {
        n = n.startsWith("/") ? n.substring(1) : n.substring(2);
      }
      if (n.endsWith("/")) {
        n = n.substring(0, n.length() - 1);
      }
      if (n.isEmpty() || (filter != null && !filter.test(n))) {
        return;
      }
      Path p = root.resolve(n).normalize();
      if (!p.startsWith(root)) {
        throw new IOException(I18n.tr("tar.unsicherer_pfad_im_archiv", "e", e.name()));
      }
      if (e.dir()) {
        Files.createDirectories(p);
      } else if (e.file()) {
        Files.createDirectories(p.getParent());
        Files.copy(data, p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        written.add(n);
      }
    });
    return written;
  }

  static long pad(long size) {
    long r = size % 512;
    return r == 0 ? 0 : 512 - r;
  }

  private static boolean readFully(InputStream in, byte[] b) throws IOException {
    int off = 0;
    while (off < b.length) {
      int n = in.read(b, off, b.length - off);
      if (n < 0) {
        if (off == 0) {
          return false;
        }
        throw new EOFException("Tar-Archiv abgeschnitten");
      }
      off += n;
    }
    return true;
  }

  private static void skip(InputStream in, long n) throws IOException {
    while (n > 0) {
      long s = in.skip(n);
      if (s <= 0) {
        if (in.read() < 0) {
          throw new EOFException("Tar-Archiv abgeschnitten");
        }
        s = 1;
      }
      n -= s;
    }
  }

  private static boolean isZero(byte[] h) {
    for (byte b : h) {
      if (b != 0) {
        return false;
      }
    }
    return true;
  }

  private static String cstr(byte[] h, int off, int len) {
    int end = off;
    while (end < off + len && h[end] != 0) {
      end++;
    }
    return new String(h, off, end - off, StandardCharsets.UTF_8);
  }

  static long parseOctal(byte[] h, int off, int len) {
    if ((h[off] & 0x80) != 0) { // base-256 (große Dateien)
      long v = 0;
      for (int i = off + 1; i < off + len; i++) {
        v = (v << 8) | (h[i] & 0xff);
      }
      return v;
    }
    long v = 0;
    for (int i = off; i < off + len; i++) {
      byte b = h[i];
      if (b == 0 || b == ' ') {
        if (v != 0) {
          break;
        }
        continue;
      }
      v = v * 8 + (b - '0');
    }
    return v;
  }

  /** Liefert genau n Bytes des darunterliegenden Streams. */
  public static final class BoundedStream extends InputStream {
    private final InputStream in;
    private long left;

    public BoundedStream(InputStream in, long n) {
      this.in = in;
      this.left = n;
    }

    @Override
    public int read() throws IOException {
      if (left <= 0) {
        return -1;
      }
      int b = in.read();
      if (b >= 0) {
        left--;
      }
      return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (left <= 0) {
        return -1;
      }
      int n = in.read(b, off, (int) Math.min(len, left));
      if (n > 0) {
        left -= n;
      }
      return n;
    }

    @Override
    public void close() {
      // darunterliegenden Stream offen lassen
    }

    void drain() throws IOException {
      Tar.skip(in, left);
      left = 0;
    }
  }
}
