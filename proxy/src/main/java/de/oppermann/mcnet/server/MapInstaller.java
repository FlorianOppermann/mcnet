package de.oppermann.mcnet.server;

import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Enumeration;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Lädt eine Map-Zip von einer URL und setzt sie als Welt eines Servers ein. */
public final class MapInstaller {

  static final Pattern URL = Pattern.compile("https://[A-Za-z0-9.\\-]+(:[0-9]{1,5})?/[A-Za-z0-9_.,:/\\-?=&%~+]*");
  private static final long MAX_BYTES = 4L * 1024 * 1024 * 1024;
  private static final HttpClient HTTP = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();

  private MapInstaller() {
  }

  public static String check(String url) {
    if (url == null || !URL.matcher(url).matches()) {
      throw new UserException("map= muss ein direkter https-Link zu einer .zip sein.");
    }
    // Dropbox-Freigabelinks direkt herunterladbar machen
    if (url.contains("dropbox.com/") && url.contains("dl=0")) {
      return url.replace("dl=0", "dl=1");
    }
    return url;
  }

  /**
   * Lädt die Zip, sucht den Ordner mit level.dat und legt ihn als world/ ab.
   * Eine vorhandene Welt wird nach world.old-&lt;zeit&gt; verschoben.
   */
  static void install(String url, Path serverDir, Consumer<String> progress)
      throws IOException, InterruptedException {
    String u = check(url);
    Path zip = serverDir.resolve(".map-download.zip");
    Files.createDirectories(serverDir);
    progress.accept("Lade Map herunter …");
    HttpRequest req = HttpRequest.newBuilder(URI.create(u))
        .header("User-Agent", "mcnet/0.9").timeout(Duration.ofMinutes(20)).build();
    HttpResponse<InputStream> res = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
    if (res.statusCode() != 200) {
      throw new UserException("Map-Download fehlgeschlagen (HTTP " + res.statusCode() + ").");
    }
    long total = 0;
    long nextReport = 50L * 1024 * 1024;
    try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(zip)) {
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) > 0) {
        out.write(buf, 0, n);
        total += n;
        if (total > MAX_BYTES) {
          throw new UserException("Map ist größer als 4 GB.");
        }
        if (total >= nextReport) {
          progress.accept("… " + (total / 1024 / 1024) + " MB");
          nextReport += 50L * 1024 * 1024;
        }
      }
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(zip);
      throw e;
    }
    try {
      extractWorld(zip, serverDir);
    } finally {
      Files.deleteIfExists(zip);
    }
    progress.accept("Map eingesetzt (" + (total / 1024 / 1024) + " MB).");
  }

  public static void extractWorld(Path zip, Path serverDir) throws IOException {
    try (ZipFile zf = new ZipFile(zip.toFile())) {
      String prefix = null;
      for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
        String name = en.nextElement().getName().replace('\\', '/');
        if (name.equals("level.dat") || name.endsWith("/level.dat")) {
          String p = name.substring(0, name.length() - "level.dat".length());
          if (prefix == null || p.length() < prefix.length()) {
            prefix = p; // die flachste level.dat gewinnt
          }
        }
      }
      if (prefix == null) {
        throw new UserException("In der Zip ist keine level.dat – ist das wirklich eine Minecraft-Welt?");
      }
      long ts = System.currentTimeMillis() / 1000;
      for (String old : new String[] {"world", "world_nether", "world_the_end"}) {
        Path p = serverDir.resolve(old);
        if (Files.exists(p)) {
          Files.move(p, serverDir.resolve(old + ".old-" + ts));
        }
      }
      Path target = serverDir.resolve("world").normalize();
      Files.createDirectories(target);
      for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
        ZipEntry e = en.nextElement();
        String name = e.getName().replace('\\', '/');
        if (!name.startsWith(prefix) || name.length() == prefix.length()) {
          continue;
        }
        Path out = target.resolve(name.substring(prefix.length())).normalize();
        if (!out.startsWith(target)) {
          throw new UserException("Ungültiger Pfad in der Zip: " + name); // Zip-Slip
        }
        if (e.isDirectory()) {
          Files.createDirectories(out);
        } else {
          Files.createDirectories(out.getParent());
          try (InputStream in = zf.getInputStream(e)) {
            Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
          }
        }
      }
      Files.deleteIfExists(target.resolve("session.lock"));
    }
  }
}
