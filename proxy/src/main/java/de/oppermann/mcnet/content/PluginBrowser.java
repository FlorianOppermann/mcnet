package de.oppermann.mcnet.content;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Plugins (Paper/Purpur) bzw. Mods (Fabric/NeoForge/Forge) von Modrinth suchen und installieren. */
public final class PluginBrowser {

  public record Hit(String slug, String title, String description, long downloads) {
  }

  private static final Pattern MC_IN_LOG =
      Pattern.compile("Starting minecraft server version ([0-9][0-9A-Za-z.\\-]*)");
  private static final Pattern MC_IN_HISTORY = Pattern.compile("\\(MC: ([0-9][0-9.]*)\\)");

  private PluginBrowser() {
  }

  public static boolean usesPlugins(ManagedServer s) {
    return s.paperLike() || "Spigot/Bukkit".equals(s.options.get("jarsoftware"));
  }

  public static String folder(ManagedServer s) {
    return usesPlugins(s) ? "plugins" : "mods";
  }

  /** Modrinth-Loader-Namen für diesen Server. */
  public static List<String> loaders(ManagedServer s) {
    if (s.type == ServerType.CUSTOM && s.jarKind() != JarInstaller.Kind.FABRIC) {
      return usesPlugins(s) ? List.of("paper", "spigot", "bukkit")
          : List.of(s.options.getOrDefault("jarsoftware", "").toLowerCase(java.util.Locale.ROOT));
    }
    if (s.jarKind() == JarInstaller.Kind.FABRIC) {
      return List.of("fabric");
    }
    if (s.type.isPaperLike()) {
      return s.type == ServerType.PURPUR ? List.of("purpur", "paper", "spigot", "bukkit")
          : List.of("paper", "spigot", "bukkit");
    }
    if (s.type == ServerType.FABRIC) {
      return List.of("fabric");
    }
    return List.of(s.loader == null ? "neoforge" : s.loader);
  }

  /** Echte Minecraft-Version (bei "LATEST" aus version_history.json von Paper). */
  public static String gameVersion(ManagedServer s, ServerFiles fs) throws IOException {
    if (!"LATEST".equals(s.version)) {
      return s.version;
    }
    byte[] h = fs.read(s.name + "/version_history.json", 65536);
    if (h != null) {
      Matcher m = MC_IN_HISTORY.matcher(new String(h, StandardCharsets.UTF_8));
      String last = null;
      while (m.find()) {
        last = m.group(1);
      }
      if (last != null) {
        return last;
      }
    }
    // Fabric/Forge schreiben keine version_history.json → Startzeile im Log
    byte[] log = fs.read(s.name + "/logs/latest.log", 262144);
    if (log != null) {
      Matcher m = MC_IN_LOG.matcher(new String(log, StandardCharsets.ISO_8859_1));
      if (m.find()) {
        return m.group(1);
      }
    }
    // LATEST = aktuelles Release laut Mojang (itzg löst LATEST bei jedem Start so auf)
    try {
      HttpRequest req = HttpRequest.newBuilder(URI.create(
          "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"))
          .header("User-Agent", ModpackInstaller.UA).timeout(Duration.ofSeconds(15)).build();
      HttpResponse<String> res = ModpackInstaller.HTTP.send(req, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() == 200) {
        String rel = Json.str(Json.obj(Json.obj(Json.parse(res.body())).get("latest")), "release");
        if (rel != null && !rel.isBlank()) {
          return rel;
        }
      }
    } catch (IOException e) {
      // unten
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    throw new UserException("Die genaue Version von " + s.name + " ist noch unbekannt – "
        + "den Server einmal starten, dann klappt es.");
  }

  public static List<Hit> search(String query, ManagedServer s, String gameVersion)
      throws IOException, InterruptedException {
    List<String> loaderFacets = new ArrayList<>();
    for (String l : loaders(s)) {
      loaderFacets.add("categories:" + l);
    }
    List<Object> facets = List.of(
        List.of("project_type:" + (usesPlugins(s) ? "plugin" : "mod")),
        loaderFacets,
        List.of("versions:" + gameVersion));
    String url = "https://api.modrinth.com/v2/search?limit=12&index=relevance&query="
        + ModpackInstaller.enc(query) + "&facets=" + ModpackInstaller.enc(Json.write(facets));
    HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", ModpackInstaller.UA)
        .timeout(Duration.ofSeconds(20)).build();
    HttpResponse<String> res = ModpackInstaller.HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    if (res.statusCode() != 200) {
      throw new IOException("Modrinth-Suche: HTTP " + res.statusCode());
    }
    return parseHits(res.body());
  }

  public static List<Hit> parseHits(String body) {
    List<Hit> out = new ArrayList<>();
    for (Object o : Json.arr(Json.obj(Json.parse(body)).get("hits"))) {
      Map<String, Object> h = Json.obj(o);
      Object d = h.get("downloads");
      String desc = String.valueOf(h.getOrDefault("description", ""));
      if (desc.length() > 120) {
        desc = desc.substring(0, 117) + "…";
      }
      out.add(new Hit(Json.str(h, "slug"), Json.str(h, "title"), desc,
          d instanceof Number n ? n.longValue() : 0));
    }
    return out;
  }

  public static List<String> installed(ServerFiles fs, ManagedServer s) throws IOException {
    return fs.list(s.name + "/" + folder(s)).stream().filter(f -> !f.dir()).map(ServerFiles.FileInfo::name)
        .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".jar")).sorted().toList();
  }

  public static boolean remove(ServerFiles fs, ManagedServer s, String file) throws IOException {
    if (!file.matches("[A-Za-z0-9_.+\\-\\[\\]() ]{1,200}\\.jar")) {
      throw new UserException("Ungültiger Dateiname.");
    }
    String rel = s.name + "/" + folder(s) + "/" + file;
    if (!fs.exists(rel)) {
      return false;
    }
    fs.delete(rel);
    return true;
  }
}
