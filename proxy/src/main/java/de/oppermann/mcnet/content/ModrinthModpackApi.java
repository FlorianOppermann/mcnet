package de.oppermann.mcnet.content;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.server.ModpackInstaller;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ModrinthModpackApi implements ModpackCreator.Api {
  @Override
  public List<ModpackCreator.Hit> search(String query, String kind, String loader, String mcVersion) throws IOException {
    List<Object> facets = new ArrayList<>();
    facets.add(List.of("project_type:" + kind));
    if (kind.equals("mod")) {
      facets.add(List.of("categories:" + loader));
    }
    facets.add(List.of("versions:" + mcVersion));
    String body = get("https://api.modrinth.com/v2/search?limit=15&index=relevance&query=" + ModpackInstaller.enc(query)
        + "&facets=" + ModpackInstaller.enc(Json.write(facets)));
    List<ModpackCreator.Hit> out = new ArrayList<>();
    for (Object o : Json.arr(Json.obj(Json.parse(body == null ? "{}" : body)).get("hits"))) {
      Map<String, Object> h = Json.obj(o);
      String desc = String.valueOf(h.getOrDefault("description", ""));
      Object d = h.get("downloads");
      out.add(new ModpackCreator.Hit(Json.str(h, "project_id"), Json.str(h, "slug"), Json.str(h, "title"),
          desc.length() > 140 ? desc.substring(0, 137) + "…" : desc, d instanceof Number n ? n.longValue() : 0,
          kind.equals("mod") ? ModpackCreator.sideOf(Json.str(h, "client_side"), Json.str(h, "server_side")) : "client",
          Json.str(h, "icon_url")));
    }
    return out;
  }

  @Override
  public ModpackCreator.Version resolve(String project, String kind, String loader, String mcVersion) throws IOException {
    List<String> loaders = switch (kind) {
      case "resourcepack" -> List.of("minecraft");
      case "shader" -> List.of("iris", "optifine", "canvas", "vanilla");
      default -> List.of(loader);
    };
    String body = get("https://api.modrinth.com/v2/project/" + ModpackInstaller.enc(project) + "/version?loaders="
        + ModpackInstaller.enc(Json.write(loaders)) + "&game_versions=" + ModpackInstaller.enc("[\"" + mcVersion + "\"]"));
    if (body == null) {
      return null;
    }
    Map<String, Object> pick = null;
    for (Object o : Json.arr(Json.parse(body))) {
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
      return null;
    }
    Map<String, Object> file = null;
    for (Object o : Json.arr(pick.get("files"))) {
      Map<String, Object> f = Json.obj(o);
      if (file == null || Boolean.TRUE.equals(f.get("primary"))) {
        file = f;
      }
    }
    if (file == null) {
      return null;
    }
    List<String> deps = new ArrayList<>();
    for (Object o : Json.arr(pick.get("dependencies"))) {
      Map<String, Object> d = Json.obj(o);
      if ("required".equals(d.get("dependency_type")) && Json.str(d, "project_id") != null) {
        deps.add(Json.str(d, "project_id"));
      }
    }
    Map<String, Object> hashes = Json.obj(file.get("hashes"));
    Object size = file.get("size");
    return new ModpackCreator.Version(Json.str(pick, "project_id"), Json.str(pick, "id"), Json.str(pick, "version_number"),
        Path.of(String.valueOf(file.get("filename"))).getFileName().toString(), String.valueOf(file.get("url")),
        Json.str(hashes, "sha1"), Json.str(hashes, "sha512"), size instanceof Number n ? n.longValue() : 0, deps);
  }

  @Override
  public ModpackCreator.Project project(String idOrSlug) throws IOException {
    String body = get("https://api.modrinth.com/v2/project/" + ModpackInstaller.enc(idOrSlug));
    if (body == null) {
      return null;
    }
    Map<String, Object> p = Json.obj(Json.parse(body));
    return new ModpackCreator.Project(Json.str(p, "id"), Json.str(p, "slug"), Json.str(p, "title"), Json.str(p, "client_side"),
        Json.str(p, "server_side"));
  }

  @Override
  public void download(String url, Path target) throws IOException {
    try {
      HttpResponse<InputStream> res = ModpackInstaller.HTTP.send(HttpRequest.newBuilder(URI.create(url))
          .header("User-Agent", ModpackInstaller.UA).timeout(Duration.ofMinutes(3)).build(),
          HttpResponse.BodyHandlers.ofInputStream());
      if (res.statusCode() != 200) {
        res.body().close();
        throw new IOException("Download: HTTP " + res.statusCode());
      }
      try (InputStream in = res.body()) {
        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Abgebrochen");
    }
  }

  @Override
  public String loaderVersion(String loader, String mcVersion) throws IOException {
    switch (loader) {
      case "fabric" -> {
        String b = get("https://meta.fabricmc.net/v2/versions/loader/" + ModpackInstaller.enc(mcVersion));
        List<Object> l = b == null ? List.of() : Json.arr(Json.parse(b));
        return l.isEmpty() ? null : Json.str(Json.obj(Json.obj(l.get(0)).get("loader")), "version");
      }
      case "neoforge" -> {
        String[] p = mcVersion.split("\\.");
        String prefix = p.length >= 3 ? p[1] + "." + p[2] : (p.length == 2 ? p[1] + ".0" : mcVersion);
        String b = get("https://maven.neoforged.net/api/maven/latest/version/releases/net/neoforged/neoforge?filter="
            + ModpackInstaller.enc(prefix));
        return b == null ? null : Json.str(Json.obj(Json.parse(b)), "version");
      }
      default -> {
        String b = get("https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json");
        Map<String, Object> promos = b == null ? Map.of() : Json.obj(Json.obj(Json.parse(b)).get("promos"));
        String v = Json.str(promos, mcVersion + "-recommended");
        return v != null ? v : Json.str(promos, mcVersion + "-latest");
      }
    }
  }

  private static String get(String url) throws IOException {
    try {
      HttpResponse<String> res = ModpackInstaller.HTTP.send(HttpRequest.newBuilder(URI.create(url))
          .header("User-Agent", ModpackInstaller.UA).timeout(Duration.ofSeconds(20)).build(),
          HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() == 404) {
        return null;
      }
      if (res.statusCode() != 200) {
        throw new IOException(I18n.tr("modrinthmodpackapi.http_von", "statusCode", res.statusCode(), "host", URI.create(url).getHost()));
      }
      return res.body();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Abgebrochen");
    }
  }
}
