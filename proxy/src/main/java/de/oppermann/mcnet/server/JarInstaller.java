package de.oppermann.mcnet.server;

import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Eigene Server-Jars (Typ "custom"): hochladen oder per Link laden, erkennen, was es ist, und in den
 * Server-Ordner legen. Paper-basierte Jars laufen wie gewohnt hinter Velocity, Fabric bekommt
 * FabricProxy-Lite, alles andere (Vanilla, Spigot, Forge …) bekommt einen eigenen Port und
 * Spieler verbinden sich direkt.
 */
public final class JarInstaller {

  /** Wie der Server ins Netzwerk eingebunden wird. */
  public enum Kind {
    PAPER("paper", "Paper-basiert – läuft über das Netzwerk"),
    FABRIC("fabric", "Fabric – läuft über das Netzwerk (FabricProxy-Lite wird ergänzt)"),
    DIRECT("direct", "ohne Proxy-Unterstützung – Spieler verbinden sich direkt über einen eigenen Port");

    public final String id;
    public final String label;

    Kind(String id, String label) {
      this.id = id;
      this.label = label;
    }

    static Kind of(String id) {
      for (Kind k : values()) {
        if (k.id.equalsIgnoreCase(id)) {
          return k;
        }
      }
      return null;
    }
  }

  /** Was in der Jar steckt: Art, Minecraft-Version (oder null) und eine kurze Beschreibung. */
  public record Info(Kind kind, String version, String software) {
  }

  public static final String FILE_NAME = "server-custom.jar";
  public static final long MAX_BYTES = 512L * 1024 * 1024;
  private static final Pattern UPLOAD = Pattern.compile("upload:([a-f0-9]{24})");
  private static final Pattern VERSION = Pattern.compile("(\\d{1,2}\\.\\d{1,2}(?:\\.\\d{1,2})?(?:-(?:pre|rc|snapshot)-?\\d+)?)");

  private JarInstaller() {
  }

  /** jar=… prüfen: https-Link oder upload:&lt;id&gt; aus dem Dashboard. */
  public static void check(String jar) {
    if (jar == null || jar.isBlank()) {
      throw new UserException("Eigene Jar: jar=https://… angeben oder im Dashboard hochladen.");
    }
    if (UPLOAD.matcher(jar).matches()) {
      return;
    }
    if (!jar.startsWith("https://") || jar.length() > 500 || jar.chars().anyMatch(c -> c <= ' ' || c == '"' || c == '\'')) {
      throw new UserException("jar= muss ein https-Link auf eine .jar sein.");
    }
  }

  /** Erkennt Paper/Purpur/Folia (Paperclip), Fabric, Vanilla, Spigot/Bukkit, Forge/NeoForge. */
  public static Info inspect(Path jar) throws IOException {
    try (ZipFile z = new ZipFile(jar.toFile())) {
      String versionsList = text(z, "META-INF/versions.list");
      String version = versionsList == null ? null : firstVersion(versionsList);
      if (z.getEntry("io/papermc/paperclip/Main.class") != null || z.getEntry("io/papermc/paperclip/Paperclip.class") != null
          || z.getEntry("io/papermc/paperclip/") != null || hasPrefix(z, "io/papermc/paperclip/")
          || hasPrefix(z, "io/papermc/paper/") || hasPrefix(z, "com/destroystokyo/paper/")) {
        String brand = versionsList != null && versionsList.toLowerCase(Locale.ROOT).contains("purpur") ? "Purpur"
            : versionsList != null && versionsList.toLowerCase(Locale.ROOT).contains("folia") ? "Folia" : "Paper";
        return new Info(Kind.PAPER, version, brand);
      }
      if (hasPrefix(z, "net/fabricmc/")) {
        String props = text(z, "install.properties");
        String gv = null;
        if (props != null) {
          Matcher m = Pattern.compile("game-version=([^\\s]+)").matcher(props);
          gv = m.find() ? m.group(1) : null;
        }
        return new Info(Kind.FABRIC, gv, "Fabric");
      }
      if (hasPrefix(z, "net/neoforged/") || hasPrefix(z, "net/minecraftforge/")) {
        return new Info(Kind.DIRECT, version, hasPrefix(z, "net/neoforged/") ? "NeoForge" : "Forge");
      }
      if (hasPrefix(z, "org/bukkit/") || hasPrefix(z, "org/spigotmc/")) {
        return new Info(Kind.DIRECT, version, "Spigot/Bukkit");
      }
      if (z.getEntry("net/minecraft/bundler/Main.class") != null || z.getEntry("net/minecraft/server/Main.class") != null
          || hasPrefix(z, "net/minecraft/")) {
        return new Info(Kind.DIRECT, version, "Vanilla");
      }
      if (z.getEntry("META-INF/MANIFEST.MF") == null) {
        throw new UserException("Das ist keine ausführbare Jar (kein Manifest).");
      }
      return new Info(Kind.DIRECT, version, "unbekannt");
    } catch (java.util.zip.ZipException e) {
      throw new UserException("Die Datei ist keine gültige .jar.");
    }
  }

  private static boolean hasPrefix(ZipFile z, String prefix) {
    return z.stream().limit(20000).anyMatch(e -> e.getName().startsWith(prefix));
  }

  private static String text(ZipFile z, String name) throws IOException {
    ZipEntry e = z.getEntry(name);
    if (e == null || e.getSize() > 1_000_000) {
      return null;
    }
    try (InputStream in = z.getInputStream(e)) {
      return new String(in.readNBytes(1_000_000), StandardCharsets.UTF_8);
    }
  }

  /** versions.list: "hash\tid\tpfad" – die Version steht in id oder pfad. */
  static String firstVersion(String versionsList) {
    for (String line : versionsList.split("\n")) {
      String[] parts = line.trim().split("\t");
      for (int i = 1; i < parts.length; i++) {
        Matcher m = VERSION.matcher(parts[i]);
        if (m.find()) {
          return m.group(1);
        }
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- Zwischenablage für Uploads

  /** Speichert einen Upload (Dashboard) und liefert die ID für jar=upload:&lt;id&gt;. */
  public static String stage(Path stageDir, InputStream body, long maxBytes) throws IOException {
    Files.createDirectories(stageDir);
    cleanup(stageDir);
    byte[] rnd = new byte[12];
    new SecureRandom().nextBytes(rnd);
    String id = HexFormat.of().formatHex(rnd);
    Path tmp = stageDir.resolve(id + ".part");
    long n;
    try (InputStream in = body) {
      n = copyLimited(in, tmp, maxBytes);
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(tmp);
      throw e;
    }
    if (n == 0) {
      Files.deleteIfExists(tmp);
      throw new UserException("Leere Datei.");
    }
    Files.move(tmp, stageDir.resolve(id + ".jar"), StandardCopyOption.REPLACE_EXISTING);
    return id;
  }

  public static Path staged(Path stageDir, String jarOption) {
    Matcher m = UPLOAD.matcher(jarOption == null ? "" : jarOption);
    if (!m.matches()) {
      return null;
    }
    Path p = stageDir.resolve(m.group(1) + ".jar");
    if (!Files.exists(p)) {
      throw new UserException("Hochgeladene Jar nicht mehr da (Uploads gelten 24 Stunden) – bitte erneut hochladen.");
    }
    return p;
  }

  /** Uploads, die älter als einen Tag sind, wegwerfen. */
  public static void cleanup(Path stageDir) {
    long limit = System.currentTimeMillis() - 24 * 3600_000L;
    try (Stream<Path> s = Files.isDirectory(stageDir) ? Files.list(stageDir) : Stream.empty()) {
      for (Path p : s.toList()) {
        if (Files.getLastModifiedTime(p).toMillis() < limit) {
          Files.deleteIfExists(p);
        }
      }
    } catch (IOException e) {
      // egal
    }
  }

  private static long copyLimited(InputStream in, Path target, long max) throws IOException {
    long total = 0;
    byte[] buf = new byte[65536];
    try (var out = Files.newOutputStream(target)) {
      int r;
      while ((r = in.read(buf)) > 0) {
        total += r;
        if (total > max) {
          throw new UserException("Die Jar ist zu groß (max. " + (max / 1048576) + " MB).");
        }
        out.write(buf, 0, r);
      }
    }
    return total;
  }

  /** jar=… in eine lokale Datei: Upload aus der Zwischenablage oder Download per Link. */
  static Path fetch(String jarOption, Path stageDir, Consumer<String> progress) throws IOException {
    check(jarOption);
    Path staged = staged(stageDir, jarOption);
    if (staged != null) {
      return staged;
    }
    progress.accept("Lade die Server-Jar herunter …");
    Path tmp = Files.createTempFile("mcnet-jar-", ".jar");
    try {
      HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
          .connectTimeout(Duration.ofSeconds(15)).build();
      HttpResponse<InputStream> res = http.send(HttpRequest.newBuilder(URI.create(jarOption))
          .timeout(Duration.ofMinutes(5)).header("User-Agent", "mcnet").GET().build(),
          HttpResponse.BodyHandlers.ofInputStream());
      if (res.statusCode() != 200) {
        res.body().close();
        throw new UserException("Download der Jar fehlgeschlagen (HTTP " + res.statusCode() + ").");
      }
      copyLimited(res.body(), tmp, MAX_BYTES);
      return tmp;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      Files.deleteIfExists(tmp);
      throw new UserException("Abgebrochen");
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(tmp);
      if (e instanceof UserException ue) {
        throw ue;
      }
      throw new UserException("Download der Jar fehlgeschlagen: " + e.getMessage());
    }
  }
}
