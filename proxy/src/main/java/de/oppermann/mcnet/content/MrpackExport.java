package de.oppermann.mcnet.content;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Client-Pack als .mrpack (Modrinth-Format): Datei bauen, geheimer Link, öffentlicher Abruf. */
public final class MrpackExport {

  private final ModpackCreator modpackCreator;

  MrpackExport(ModpackCreator modpackCreator) {
    this.modpackCreator = modpackCreator;
  }

  String fileName(ModpackCreator.Manifest m) {
    String base = (m.name == null ? m.server : m.name).replaceAll("[^A-Za-z0-9_.-]+", "-");
    return base + "-v" + Math.max(1, m.version) + ".mrpack";
  }

  public String link(ModpackCreator.Manifest m) {
    String base = modpackCreator.publicBase.get();
    return base == null || m.version == 0 ? null : base + "pack/" + m.token + "/" + fileName(m);
  }

  /** Baut das .mrpack nach Modrinth-Format (Mods als Links, Configs als overrides). */
  byte[] mrpack(ModpackCreator.Manifest m) throws IOException {
    if (m.version == 0) {
      throw new UserException(I18n.tr("mrpackexport.erst_uebernehmen_dann_gibt_es"));
    }
    List<Object> files = new ArrayList<>();
    for (ModpackCreator.Entry e : m.entries.values()) {
      if (e.sha512() == null || e.sha1() == null) {
        continue;
      }
      String path = switch (e.kind()) {
        case "resourcepack" -> "resourcepacks/";
        case "shader" -> "shaderpacks/";
        default -> "mods/";
      } + e.file();
      Map<String, Object> f = new LinkedHashMap<>();
      f.put("path", path);
      f.put("hashes", Map.of("sha1", e.sha1(), "sha512", e.sha512()));
      f.put("env", Map.of("client", e.side().equals("server") ? "unsupported" : "required",
          "server", e.side().equals("client") ? "unsupported" : "required"));
      f.put("downloads", List.of(e.url()));
      f.put("fileSize", e.size());
      files.add(f);
    }
    Map<String, Object> deps = new LinkedHashMap<>();
    deps.put("minecraft", m.mcVersion);
    if (m.loaderVersion != null) {
      deps.put(m.loader.equals("fabric") ? "fabric-loader" : m.loader, m.loaderVersion);
    }
    Map<String, Object> index = new LinkedHashMap<>();
    index.put("formatVersion", 1);
    index.put("game", "minecraft");
    index.put("versionId", String.valueOf(m.version));
    index.put("name", m.name == null ? m.server : m.name);
    index.put("summary", I18n.tr("mrpackexport.client_pack_fuer_mcnet", "server", m.server));
    index.put("files", files);
    index.put("dependencies", deps);
    ByteArrayOutputStream bo = new ByteArrayOutputStream();
    try (ZipOutputStream z = new ZipOutputStream(bo)) {
      z.putNextEntry(new ZipEntry("modrinth.index.json"));
      z.write(Json.write(index).getBytes(StandardCharsets.UTF_8));
      Path cfg = modpackCreator.configRoot(m.server);
      if (Files.isDirectory(cfg)) {
        try (Stream<Path> w = Files.walk(cfg)) {
          for (Path p : w.filter(Files::isRegularFile).sorted().toList()) {
            z.putNextEntry(new ZipEntry("overrides/" + cfg.relativize(p).toString().replace('\\', '/')));
            z.write(Files.readAllBytes(p));
          }
        }
      }
    }
    return bo.toByteArray();
  }

  /** Öffentlicher Abruf /pack/&lt;token&gt;/&lt;datei&gt; (Karten-Port). */
  public WebResponse serve(String path) {
    Matcher x = Pattern.compile("/pack/([a-f0-9]{32})/[^/]{1,120}").matcher(path);
    if (!x.matches()) {
      return WebResponse.error(404, I18n.tr("mrpackexport.nicht_gefunden"));
    }
    for (ManagedServer s : modpackCreator.mgr.all()) {
      try {
        if (!modpackCreator.exists(s.name)) {
          continue;
        }
        ModpackCreator.Manifest m = modpackCreator.get(s.name);
        if (x.group(1).equals(m.token) && m.version > 0) {
          WebResponse r = new WebResponse();
          r.type = "application/x-modrinth-modpack+zip";
          r.body = mrpack(m);
          r.headers.put("Content-Disposition", "attachment; filename=\"" + fileName(m) + "\"");
          r.headers.put("Cache-Control", "no-store");
          return r;
        }
      } catch (IOException | RuntimeException e) {
        modpackCreator.log.warn("Modpack von " + s.name + " nicht lieferbar: " + e.getMessage());
      }
    }
    return WebResponse.error(404, I18n.tr("mrpackexport.nicht_gefunden"));
  }
}
