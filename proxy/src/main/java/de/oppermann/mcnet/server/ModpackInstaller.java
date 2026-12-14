package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Modpacks von CurseForge/Modrinth und die passende Proxy-Mod für Velocity. */
public final class ModpackInstaller {

  public static final List<String> LOADERS = List.of("neoforge", "forge", "fabric");
  static final Pattern PACK_VALUE = Pattern.compile("[A-Za-z0-9_.,:/\\-?=&%]{1,200}");

  enum Platform { CURSEFORGE, MODRINTH }

  /** pack=… zerlegt: Link oder curseforge:slug / modrinth:slug. */
  public record Source(Platform platform, String value, boolean url) {

    /** Umgebungsvariablen für itzg/minecraft-server. */
    public List<String> env() {
      if (platform == Platform.CURSEFORGE) {
        return List.of("TYPE=AUTO_CURSEFORGE", (url ? "CF_PAGE_URL=" : "CF_SLUG=") + value);
      }
      return List.of("TYPE=MODRINTH", "MODRINTH_MODPACK=" + value);
    }
  }

  public static final HttpClient HTTP = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NORMAL)
      .connectTimeout(Duration.ofSeconds(10))
      .build();

  public static final String UA = "mcnet/0.9 (Minecraft network manager; github.com/oppermann)";

  private ModpackInstaller() {
  }

  public static Source parse(String pack) {
    if (pack == null || pack.isBlank() || !PACK_VALUE.matcher(pack).matches()) {
      throw new UserException(I18n.tr("modpackinstaller.pack_fehlt_oder_ist_ungueltig"));
    }
    String p = pack.trim();
    String lower = p.toLowerCase(Locale.ROOT);
    if (lower.startsWith("https://www.curseforge.com/") || lower.startsWith("https://curseforge.com/")) {
      return new Source(Platform.CURSEFORGE, p, true);
    }
    if (lower.startsWith("https://modrinth.com/")) {
      return new Source(Platform.MODRINTH, p, true);
    }
    int colon = p.indexOf(':');
    if (colon > 0) {
      String prefix = lower.substring(0, colon);
      String slug = p.substring(colon + 1);
      if (!slug.matches("[A-Za-z0-9_\\-]{1,100}")) {
        throw new UserException(I18n.tr("modpackinstaller.ungueltiger_modpack_slug", "slug", slug));
      }
      switch (prefix) {
        case "curseforge", "cf" -> {
          return new Source(Platform.CURSEFORGE, slug, false);
        }
        case "modrinth", "mr" -> {
          return new Source(Platform.MODRINTH, slug, false);
        }
        default -> { }
      }
    }
    throw new UserException(I18n.tr("modpackinstaller.bitte_angeben_woher_pack_kommt"));
  }

  public static String checkLoader(String loader) {
    String l = loader == null ? "" : loader.toLowerCase(Locale.ROOT);
    if (!LOADERS.contains(l)) {
      throw new UserException(I18n.tr("modpackinstaller.loader_muss_neoforge_forge_oder"));
    }
    return l;
  }

  /** Mod, die Velocitys Modern Forwarding auf dem Server nachrüstet. */
  static String proxyModSlug(String loader) {
    return loader.equals("fabric") ? "fabricproxy-lite" : "proxy-compatible-forge";
  }

  /** Java-Image passend zu Loader und Minecraft-Version. */
  public static String javaTag(String loader, String version) {
    int[] p = MinecraftVersions.parse(version);
    if (loader.equals("forge") && p != null && p[0] == 1 && p[1] < 18) {
      return "java8"; // alte Forge-Installer laufen nur unter Java 8
    }
    return MinecraftVersions.javaTag(version);
  }

  /** Konfiguration der Proxy-Mod mit dem Forwarding-Secret. */
  static void writeProxyConfig(Path dir, String loader, String secret) throws IOException {
    String esc = secret.replace("\\", "\\\\").replace("\"", "\\\"");
    Path file;
    String content;
    if (loader.equals("fabric")) {
      file = dir.resolve("config/FabricProxy-Lite.toml");
      content = """
          hackOnlineMode = true
          hackEarlySend = false
          hackMessageChain = true
          disconnectMessage = "Bitte über das Netzwerk verbinden."
          secret = "%s"
          """.formatted(esc);
    } else {
      file = dir.resolve("config/proxy-compatible-forge.toml");
      content = """
          [forwarding]
          enabled = true
          mode = "MODERN"
          secret = "%s"
          """.formatted(esc);
    }
    if (!Files.exists(file)) {
      Files.createDirectories(file.getParent());
      Files.writeString(file, content, StandardCharsets.UTF_8);
    }
  }

  // ---------------------------------------------------------------- Modrinth-Download

  /**
   * Lädt die neueste passende Version eines Modrinth-Projekts nach mods/.
   * Liefert den Dateinamen.
   */
  static String downloadMod(String slug, String loader, String gameVersion, Path modsDir)
      throws IOException, InterruptedException {
    return downloadMod(slug, List.of(loader), gameVersion, modsDir);
  }

  /** Wie oben, akzeptiert aber mehrere Loader (z. B. paper, spigot, bukkit für Plugins). */
  static String downloadMod(String slug, List<String> loaders, String gameVersion, Path modsDir)
      throws IOException, InterruptedException {
    String loader = String.join("/", loaders);
    // gameVersion null: neueste Version für den Loader, egal für welche Minecraft-Version (Plugins)
    String q = "?loaders=" + enc(Json.write(loaders))
        + (gameVersion == null ? "" : "&game_versions=" + enc("[\"" + gameVersion + "\"]"));
    HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.modrinth.com/v2/project/"
        + enc(slug) + "/version" + q)).header("User-Agent", UA).timeout(Duration.ofSeconds(20)).build();
    HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() != 200) {
      throw new IOException(I18n.tr("modpackinstaller.modrinth_antwortet_fuer", "statusCode", res.statusCode(), "slug", slug));
    }
    List<Object> versions = Json.arr(Json.parse(res.body()));
    Map<String, Object> pick = null;
    for (Object o : versions) { // Modrinth liefert neueste zuerst; Release bevorzugen
      Map<String, Object> v = Json.obj(o);
      if (pick == null) {
        pick = v;
      }
      if ("release".equals(v.get("version_type"))) {
        pick = v;
        break;
      }
    }
    if (pick == null) {
      throw new UserException(I18n.tr("modpackinstaller.gibt_es_nicht_fuer_stimmen", "slug", slug, "loader", loader, "gameVersion", gameVersion));
    }
    Map<String, Object> file = null;
    for (Object o : Json.arr(pick.get("files"))) {
      Map<String, Object> f = Json.obj(o);
      if (file == null || Boolean.TRUE.equals(f.get("primary"))) {
        file = f;
      }
    }
    if (file == null) {
      throw new IOException(I18n.tr("modpackinstaller.keine_datei_fuer", "slug", slug));
    }
    String name = Path.of(String.valueOf(file.get("filename"))).getFileName().toString();
    Files.createDirectories(modsDir);
    HttpRequest dl = HttpRequest.newBuilder(URI.create(String.valueOf(file.get("url"))))
        .header("User-Agent", UA).timeout(Duration.ofMinutes(2)).build();
    HttpResponse<InputStream> body = HTTP.send(dl, HttpResponse.BodyHandlers.ofInputStream());
    if (body.statusCode() != 200) {
      throw new IOException(I18n.tr("modpackinstaller.download_von_fehlgeschlagen", "slug", slug, "statusCode", body.statusCode()));
    }
    try (InputStream in = body.body()) {
      Files.copy(in, modsDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
    }
    return name;
  }

  public static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }
}
