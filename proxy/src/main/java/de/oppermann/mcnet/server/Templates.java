package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.util.FileUtils;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Vorlagen: gespeicherte Server-Konfiguration (Typ, Version, RAM, Optionen) und
 * optional ein Datei-Schnappschuss (Plugins, Mods, Configs – auf Wunsch mit Welt).
 * Liegen unter plugins/mcnet/templates/&lt;name&gt;/.
 */
public final class Templates {

  public record Template(String name, String type, String version, String ram, Map<String, String> options,
                  boolean hasFiles, boolean withWorld, String from, long created) {

    Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", name);
      m.put("type", type);
      m.put("version", version);
      m.put("ram", ram);
      m.put("options", new LinkedHashMap<>(options));
      m.put("hasFiles", hasFiles);
      m.put("withWorld", withWorld);
      m.put("from", from);
      m.put("created", created);
      return m;
    }

    static Template fromJson(Map<String, Object> m) {
      Map<String, String> opts = new LinkedHashMap<>();
      for (Map.Entry<String, Object> e : Json.obj(m.get("options")).entrySet()) {
        opts.put(e.getKey(), String.valueOf(e.getValue()));
      }
      Object c = m.get("created");
      return new Template(Json.str(m, "name"), Json.str(m, "type"), Json.str(m, "version"),
          Json.str(m, "ram"), opts, Boolean.TRUE.equals(m.get("hasFiles")),
          Boolean.TRUE.equals(m.get("withWorld")), Json.str(m, "from"),
          c instanceof Number n ? n.longValue() : 0);
    }
  }

  /** Was beim Schnappschuss nie mitkopiert wird (wird neu erzeugt oder ist serverspezifisch). */
  private static final Set<String> SKIP = Set.of("logs", "crash-reports", "libraries", "versions",
      "cache", ".fabric", "debug", "usercache.json", "ops.json", "banned-players.json",
      "banned-ips.json", "whitelist.json", "session.lock", ".rcon-cli.env", ".rcon-cli.yaml",
      "eula.txt");

  private final Path dir;

  public Templates(Path dataDir) {
    this.dir = dataDir.resolve("templates");
  }

  public static void checkName(String name) {
    if (name == null || !ServerManager.NAME.matcher(name).matches()) {
      throw new UserException(I18n.tr("templates.vorlagen_name_nur_a_z"));
    }
  }

  public List<Template> list() {
    List<Template> out = new ArrayList<>();
    if (!Files.isDirectory(dir)) {
      return out;
    }
    try (Stream<Path> s = Files.list(dir)) {
      for (Path p : s.sorted().toList()) {
        Template t = read(p.resolve("template.json"));
        if (t != null) {
          out.add(t);
        }
      }
    } catch (IOException ignored) {
      // leer
    }
    return out;
  }

  public Template get(String name) {
    return name == null ? null : read(dir.resolve(name).resolve("template.json"));
  }

  private static Template read(Path file) {
    try {
      return Template.fromJson(Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8))));
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  public void save(Template t) throws IOException {
    checkName(t.name());
    Path d = dir.resolve(t.name());
    Files.createDirectories(d);
    Files.writeString(d.resolve("template.json"), Json.write(t.toJson()), StandardCharsets.UTF_8);
  }

  public void delete(String name) throws IOException {
    checkName(name);
    ServerManager.deleteRecursively(dir.resolve(name));
  }

  public Path filesDir(String name) {
    return dir.resolve(name).resolve("files");
  }

  /** Kopiert die Dateien eines Servers in die Vorlage (ohne Welt, außer withWorld). */
  public void snapshot(ServerFiles fs, String serverRel, String name, boolean withWorld) throws IOException {
    Path files = filesDir(name);
    ServerManager.deleteRecursively(files);
    Files.createDirectories(files);
    fs.pull(serverRel, files, rel -> {
      String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
      if (SKIP.contains(top) || SKIP.contains(rel)) {
        return false;
      }
      if (!rel.contains("/") && rel.endsWith(".jar")) {
        return false; // Server-Jar wird neu geladen
      }
      return withWorld || !FileUtils.isWorldDir(top);
    });
  }

  /** Kopiert den Schnappschuss einer Vorlage in einen (neuen) Server-Ordner. */
  public void applyFiles(String name, Path serverDir) throws IOException {
    Path files = filesDir(name);
    if (Files.isDirectory(files)) {
      FileUtils.copyTree(files, serverDir, rel -> true);
    }
  }
}
