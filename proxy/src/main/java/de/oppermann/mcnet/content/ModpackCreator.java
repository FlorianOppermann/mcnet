package de.oppermann.mcnet.content;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;

/**
 * Modpack-Ersteller (nur im Dashboard): zu einem Fabric-, NeoForge- oder Forge-Server stellt man Mods,
 * Resource- und Shaderpacks von Modrinth zusammen (Versionen fest, Abhängigkeiten automatisch) und lädt
 * eigene Config-Dateien hoch. "Übernehmen" legt die Server-Mods und Configs auf den Server; für die
 * Spieler gibt es das Client-Pack als .mrpack (Prism, Modrinth App, ATLauncher) unter einem
 * unerratbaren öffentlichen Link auf dem Karten-Port.
 */
public final class ModpackCreator {
  private final MrpackExport export = new MrpackExport(this);


  static final Set<String> KINDS = Set.of("mod", "resourcepack", "shader");
  static final Set<String> SIDES = Set.of("both", "client", "server");
  /** Bringt mcnet/itzg auf Fabric-Servern schon selbst mit – nicht doppelt auf den Server legen. */
  static final Set<String> SERVER_MANAGED = Set.of("fabric-api", "fabricproxy-lite");
  private static final Pattern CONFIG_PATH = Pattern.compile("(config|defaultconfigs|kubejs)(/[A-Za-z0-9_.+\\-]{1,80}){1,6}");
  private static final Pattern FABRIC_JAR = Pattern.compile("fabric-server-mc\\.[^-]+-loader\\.([0-9][0-9A-Za-z.+\\-]*)-launcher.*\\.jar");

  public record Hit(String project, String slug, String title, String description, long downloads, String side, String icon) {
    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("project", project);
      m.put("slug", slug);
      m.put("title", title);
      m.put("description", description);
      m.put("downloads", downloads);
      m.put("side", side);
      m.put("icon", icon);
      return m;
    }
  }

  public record Version(String projectId, String versionId, String number, String file, String url, String sha1,
      String sha512, long size, List<String> deps) {
  }

  public record Project(String id, String slug, String title, String client, String server) {
    String side() {
      return sideOf(client, server);
    }
  }

  /** Ein Eintrag im Pack (fest auf eine Version). */
  public record Entry(String project, String slug, String title, String kind, String side, boolean auto,
      String versionId, String number, String file, String url, String sha1, String sha512, long size,
      List<String> deps) {
    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("project", project);
      m.put("slug", slug);
      m.put("title", title);
      m.put("kind", kind);
      m.put("side", side);
      m.put("auto", auto);
      m.put("versionId", versionId);
      m.put("number", number);
      m.put("file", file);
      m.put("url", url);
      m.put("sha1", sha1);
      m.put("sha512", sha512);
      m.put("size", size);
      m.put("deps", deps);
      return m;
    }

    static Entry of(Map<String, Object> m) {
      List<String> deps = new ArrayList<>();
      for (Object o : Json.arr(m.get("deps"))) {
        deps.add(String.valueOf(o));
      }
      Object size = m.get("size");
      return new Entry(Json.str(m, "project"), Json.str(m, "slug"), Json.str(m, "title"), Json.str(m, "kind"),
          Json.str(m, "side"), Boolean.TRUE.equals(m.get("auto")), Json.str(m, "versionId"), Json.str(m, "number"),
          Json.str(m, "file"), Json.str(m, "url"), Json.str(m, "sha1"), Json.str(m, "sha512"),
          size instanceof Number n ? n.longValue() : 0, deps);
    }

    Entry withSide(String s) {
      return new Entry(project, slug, title, kind, s, auto, versionId, number, file, url, sha1, sha512, size, deps);
    }

    Entry withAuto(boolean a) {
      return new Entry(project, slug, title, kind, side, a, versionId, number, file, url, sha1, sha512, size, deps);
    }
  }

  /** Modrinth-Zugriff, für Tests ersetzbar. */
  public interface Api {
    List<Hit> search(String query, String kind, String loader, String mcVersion) throws IOException;

    Version resolve(String project, String kind, String loader, String mcVersion) throws IOException;

    Project project(String idOrSlug) throws IOException;

    void download(String url, Path target) throws IOException;

    /** Neueste Loader-Version für diese Minecraft-Version (Fallback, wenn der Server sie nicht verrät). */
    String loaderVersion(String loader, String mcVersion) throws IOException;
  }

  /** Das Pack eines Servers. */
  public static final class Manifest {
    String server;
    public String loader;
    public String mcVersion;
    public String loaderVersion;
    public String name;
    public int version;
    public String token;
    public boolean dirty;
    public Map<String, Entry> entries = new LinkedHashMap<>();
    Map<String, String> serverFiles = new TreeMap<>();

    Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("server", server);
      m.put("loader", loader);
      m.put("mcVersion", mcVersion);
      m.put("loaderVersion", loaderVersion);
      m.put("name", name);
      m.put("version", version);
      m.put("token", token);
      m.put("dirty", dirty);
      m.put("entries", entries.values().stream().map(Entry::json).toList());
      m.put("serverFiles", serverFiles);
      return m;
    }
  }

  final ServerManager mgr;
  private final Path dir;
  private final Path cache;
  final Logger log;
  private final SecureRandom random = new SecureRandom();
  public volatile Api api = new ModrinthModpackApi();
  public volatile java.util.function.Supplier<String> publicBase = () -> null;

  public ModpackCreator(ServerManager mgr, Path dataDir, Logger log) {
    this.mgr = mgr;
    this.dir = dataDir.resolve("modpacks");
    this.cache = dataDir.resolve("plugin-cache");
    this.log = log;
  }

  public static String sideOf(String client, String server) {
    if ("unsupported".equals(server)) {
      return "client";
    }
    if ("unsupported".equals(client)) {
      return "server";
    }
    return "both";
  }

  /** Loader eines Servers für den Ersteller, sonst Fehler. */
  static String loaderOf(ManagedServer s) {
    if (s.type == ServerType.FABRIC || (s.type == ServerType.CUSTOM && s.jarKind() == JarInstaller.Kind.FABRIC)) {
      return "fabric";
    }
    if (s.type == ServerType.NEOFORGE) {
      return "neoforge";
    }
    if (s.type == ServerType.FORGE) {
      return "forge";
    }
    throw new UserException(I18n.tr("modpackcreator.den_modpack_ersteller_gibt_es", "value", (s.type == ServerType.MODPACK ? I18n.tr("modpackcreator.nutzt_schon_fertiges_modpack", "name", s.name) : ".")));
  }

  // ---------------------------------------------------------------- Laden & Speichern

  public synchronized Manifest get(String server) throws IOException {
    ManagedServer s = mgr.require(server);
    Path f = dir.resolve(s.name + ".json");
    Manifest m = new Manifest();
    if (Files.exists(f)) {
      Map<String, Object> j = Json.obj(Json.parse(Files.readString(f)));
      m.server = s.name;
      m.loader = Json.str(j, "loader");
      m.mcVersion = Json.str(j, "mcVersion");
      m.loaderVersion = Json.str(j, "loaderVersion");
      m.name = Json.str(j, "name");
      m.version = j.get("version") instanceof Number n ? n.intValue() : 0;
      m.token = Json.str(j, "token");
      m.dirty = Boolean.TRUE.equals(j.get("dirty"));
      for (Object o : Json.arr(j.get("entries"))) {
        Entry e = Entry.of(Json.obj(o));
        m.entries.put(e.project(), e);
      }
      Json.obj(j.get("serverFiles")).forEach((k, v) -> m.serverFiles.put(k, String.valueOf(v)));
      return m;
    }
    m.server = s.name;
    m.loader = loaderOf(s);
    m.mcVersion = s.mcVersion != null ? s.mcVersion : PluginBrowser.gameVersion(s, mgr.filesOf(s));
    m.name = s.name;
    m.token = HexFormat.of().formatHex(randomBytes());
    return m;
  }

  private byte[] randomBytes() {
    byte[] b = new byte[16];
    random.nextBytes(b);
    return b;
  }

  private synchronized void save(Manifest m) throws IOException {
    Files.createDirectories(dir);
    Path tmp = dir.resolve(m.server + ".json.tmp");
    Files.writeString(tmp, Json.write(m.json()), StandardCharsets.UTF_8);
    Files.move(tmp, dir.resolve(m.server + ".json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  public boolean exists(String server) {
    return Files.exists(dir.resolve(server + ".json"));
  }

  /** Server gelöscht: Pack und Configs weg. */
  public synchronized void forget(String server) {
    try {
      Files.deleteIfExists(dir.resolve(server + ".json"));
      ServerManager.deleteRecursively(dir.resolve(server));
    } catch (IOException e) {
      log.warn("Modpack von " + server + " nicht gelöscht: " + e.getMessage());
    }
  }

  // ---------------------------------------------------------------- Bearbeiten

  public List<Hit> search(String server, String query, String kind) throws IOException {
    Manifest m = get(server);
    checkKind(kind);
    if (query == null || query.isBlank()) {
      throw new UserException(I18n.tr("modpackcreator.suchbegriff_fehlt"));
    }
    return api.search(query.strip(), kind, m.loader, m.mcVersion);
  }

  private static void checkKind(String kind) {
    if (!KINDS.contains(kind)) {
      throw new UserException(I18n.tr("modpackcreator.art_muss_mod_resourcepack_oder"));
    }
  }

  /** Projekt hinzufügen (samt Pflicht-Abhängigkeiten). Liefert die neu hinzugekommenen Einträge. */
  public synchronized List<Entry> add(String server, String project, String kind) throws IOException {
    checkKind(kind);
    Manifest m = get(server);
    List<Entry> added = new ArrayList<>();
    addRec(m, project, kind, false, added, new java.util.HashSet<>());
    if (added.isEmpty()) {
      throw new UserException(I18n.tr("modpackcreator.ist_schon_im_pack"));
    }
    m.dirty = true;
    save(m);
    return added;
  }

  private void addRec(Manifest m, String project, String kind, boolean auto, List<Entry> added, Set<String> seen)
      throws IOException {
    if (!seen.add(project)) {
      return;
    }
    Project p = api.project(project);
    if (p == null) {
      throw new UserException(I18n.tr("modpackcreator.projekt_gibt_es_auf_modrinth", "project", project));
    }
    if (m.entries.containsKey(p.id())) {
      Entry e = m.entries.get(p.id());
      if (!auto && e.auto()) {
        m.entries.put(p.id(), e.withAuto(false)); // jetzt ausdrücklich gewollt
      }
      return;
    }
    Version v = api.resolve(p.id(), kind, m.loader, m.mcVersion);
    if (v == null) {
      if (auto) {
        log.warn("Abhängigkeit " + p.slug() + " fehlt für " + m.loader + " " + m.mcVersion);
        return;
      }
      throw new UserException(I18n.tr("modpackcreator.gibt_es_nicht_fuer", "title", p.title(), "label", label(m.loader), "mcVersion", m.mcVersion));
    }
    String side = kind.equals("mod") ? p.side() : "client";
    Entry e = new Entry(p.id(), p.slug(), p.title(), kind, side, auto, v.versionId(), v.number(), v.file(), v.url(),
        v.sha1(), v.sha512(), v.size(), v.deps());
    m.entries.put(p.id(), e);
    added.add(e);
    if (kind.equals("mod")) {
      for (String d : v.deps()) {
        addRec(m, d, "mod", true, added, seen);
      }
    }
  }

  public static String label(String loader) {
    return switch (loader) {
      case "neoforge" -> "NeoForge";
      case "forge" -> "Forge";
      default -> "Fabric";
    };
  }

  /** Entfernen; automatisch geholte Abhängigkeiten, die niemand mehr braucht, gehen mit. */
  public synchronized List<String> remove(String server, String project) throws IOException {
    Manifest m = get(server);
    Entry e = find(m, project);
    m.entries.remove(e.project());
    List<String> gone = new ArrayList<>(List.of(e.slug()));
    boolean again = true;
    while (again) {
      again = false;
      Set<String> needed = new java.util.HashSet<>();
      for (Entry x : m.entries.values()) {
        needed.addAll(x.deps());
      }
      for (Entry x : List.copyOf(m.entries.values())) {
        if (x.auto() && !needed.contains(x.project())) {
          m.entries.remove(x.project());
          gone.add(x.slug());
          again = true;
        }
      }
    }
    m.dirty = true;
    save(m);
    return gone;
  }

  private static Entry find(Manifest m, String project) {
    for (Entry e : m.entries.values()) {
      if (e.project().equals(project) || e.slug().equalsIgnoreCase(project)) {
        return e;
      }
    }
    throw new UserException(I18n.tr("modpackcreator.ist_nicht_im_pack", "project", project));
  }

  public synchronized void setSide(String server, String project, String side) throws IOException {
    if (!SIDES.contains(side)) {
      throw new UserException(I18n.tr("modpackcreator.seite_muss_both_client_oder"));
    }
    Manifest m = get(server);
    Entry e = find(m, project);
    if (!e.kind().equals("mod") && !side.equals("client")) {
      throw new UserException(I18n.tr("modpackcreator.resource_und_shaderpacks_gibt_es"));
    }
    m.entries.put(e.project(), e.withSide(side));
    m.dirty = true;
    save(m);
  }

  public synchronized void setMeta(String server, String name, String loaderVersion) throws IOException {
    Manifest m = get(server);
    if (name != null && !name.isBlank()) {
      if (name.length() > 40) {
        throw new UserException(I18n.tr("modpackcreator.name_zu_lang_max_40"));
      }
      m.name = name.strip();
    }
    if (loaderVersion != null) {
      String lv = loaderVersion.strip();
      if (!lv.isEmpty() && !lv.matches("[0-9][0-9A-Za-z.+\\-]{0,40}")) {
        throw new UserException(I18n.tr("modpackcreator.ungueltige_loader_version"));
      }
      m.loaderVersion = lv.isEmpty() ? null : lv;
    }
    m.dirty = true;
    save(m);
  }

  /** Alle Einträge auf die neueste passende Version heben. Liefert "slug alt → neu". */
  public synchronized List<String> updateAll(String server) throws IOException {
    Manifest m = get(server);
    List<String> changed = new ArrayList<>();
    for (Entry e : List.copyOf(m.entries.values())) {
      Version v = api.resolve(e.project(), e.kind(), m.loader, m.mcVersion);
      if (v == null || v.versionId().equals(e.versionId())) {
        continue;
      }
      m.entries.put(e.project(), new Entry(e.project(), e.slug(), e.title(), e.kind(), e.side(), e.auto(),
          v.versionId(), v.number(), v.file(), v.url(), v.sha1(), v.sha512(), v.size(), v.deps()));
      changed.add(e.slug() + " " + e.number() + " → " + v.number());
      if (e.kind().equals("mod")) {
        List<Entry> added = new ArrayList<>();
        for (String d : v.deps()) {
          addRec(m, d, "mod", true, added, new java.util.HashSet<>(m.entries.keySet()));
        }
        added.forEach(a -> changed.add("+ " + a.slug()));
      }
    }
    if (!changed.isEmpty()) {
      m.dirty = true;
      save(m);
    }
    return changed;
  }

  // ---------------------------------------------------------------- Configs

  Path configRoot(String server) {
    return dir.resolve(server).resolve("overrides");
  }

  public static String checkConfigPath(String path) {
    String p = path == null ? "" : path.replace('\\', '/').replaceAll("^/+", "");
    if (!CONFIG_PATH.matcher(p).matches() || p.contains("..")) {
      throw new UserException(I18n.tr("modpackcreator.configs_liegen_unter_config_defaultconfigs"));
    }
    return p;
  }

  public synchronized void putConfig(String server, String path, InputStream in, long max) throws IOException {
    Manifest m = get(server);
    String p = checkConfigPath(path);
    Path f = configRoot(m.server).resolve(p);
    Files.createDirectories(f.getParent());
    byte[] b = in.readNBytes((int) max + 1);
    if (b.length > max) {
      throw new UserException(I18n.tr("modpackcreator.config_datei_zu_gross_max", "value", (max / 1024)));
    }
    Files.write(f, b);
    m.dirty = true;
    save(m);
  }

  public synchronized void deleteConfig(String server, String path) throws IOException {
    Manifest m = get(server);
    Files.deleteIfExists(configRoot(m.server).resolve(checkConfigPath(path)));
    m.dirty = true;
    save(m);
  }

  public List<Map<String, Object>> configs(String server) throws IOException {
    Path root = configRoot(server);
    List<Map<String, Object>> out = new ArrayList<>();
    if (!Files.isDirectory(root)) {
      return out;
    }
    try (Stream<Path> w = Files.walk(root)) {
      for (Path p : w.filter(Files::isRegularFile).sorted().toList()) {
        out.add(Map.of("path", root.relativize(p).toString().replace('\\', '/'), "size", Files.size(p)));
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- Übernehmen (Server-Seite)

  /**
   * Legt Server-Mods (beide Seiten + nur Server) und Configs auf den Server, räumt Mods weg, die nicht
   * mehr im Pack sind (nur eigene Dateien), und erhöht die Pack-Version.
   */
  public synchronized String apply(String server, Consumer<String> progress) throws IOException {
    Manifest m = get(server);
    ManagedServer s = mgr.require(server);
    ServerFiles fs = mgr.filesOf(s);
    if (m.loaderVersion == null) {
      m.loaderVersion = detectLoaderVersion(s, fs, m);
    }
    String folder = s.name + "/mods";
    Set<String> present = new java.util.HashSet<>();
    for (ServerFiles.FileInfo f : fs.list(folder)) {
      if (!f.dir()) {
        present.add(f.name());
      }
    }
    Map<String, Entry> wanted = new LinkedHashMap<>();
    for (Entry e : m.entries.values()) {
      if (e.kind().equals("mod") && !e.side().equals("client") && !SERVER_MANAGED.contains(e.slug())) {
        wanted.put(e.project(), e);
      }
    }
    int added = 0;
    int removed = 0;
    for (Entry e : wanted.values()) {
      String have = m.serverFiles.get(e.project());
      if (e.file().equals(have) && present.contains(have)) {
        continue;
      }
      Path cached = cached(e);
      Path stage = Files.createTempDirectory("mcnet-modpack-");
      try {
        Files.copy(cached, stage.resolve(e.file()));
        fs.push(stage, folder);
      } finally {
        ServerManager.deleteRecursively(stage);
      }
      if (have != null && !have.equals(e.file()) && present.contains(have)) {
        fs.delete(folder + "/" + have);
      }
      m.serverFiles.put(e.project(), e.file());
      added++;
      progress.accept("+ " + e.file());
    }
    for (String project : List.copyOf(m.serverFiles.keySet())) {
      if (!wanted.containsKey(project)) {
        String f = m.serverFiles.remove(project);
        if (present.contains(f)) {
          fs.delete(folder + "/" + f);
          removed++;
          progress.accept("- " + f);
        }
      }
    }
    Path cfg = configRoot(m.server);
    if (Files.isDirectory(cfg)) {
      fs.push(cfg, s.name);
    }
    m.version++;
    m.dirty = false;
    save(m);
    String link = export.link(m);
    log.info(s.name + ": Modpack v" + m.version + " übernommen (+" + added + " / -" + removed + ")");
    mgr.event(I18n.shared(() -> I18n.tr("modpackcreator.modpack_fuer_ist_jetzt_v", "md", DiscordBot.md(m.name), "name", s.name, "version", m.version, "value", (link == null ? "" : I18n.tr("modpackcreator.client_pack", "link", link)))));
    return I18n.tr("modpackcreator.modpack_v_uebernommen_mods_auf", "version", m.version, "size", wanted.size(), "added", added, "removed", removed);
  }

  /** Loader-Version: aus dem Server-Ordner gelesen, sonst die neueste laut Loader-Seite. */
  String detectLoaderVersion(ManagedServer s, ServerFiles fs, Manifest m) {
    String lv = s.options.get("loaderversion");
    if (lv != null) {
      return lv;
    }
    try {
      if (m.loader.equals("fabric")) {
        for (ServerFiles.FileInfo f : fs.list(s.name)) {
          Matcher x = FABRIC_JAR.matcher(f.name());
          if (x.matches()) {
            return x.group(1);
          }
        }
      } else {
        String lib = m.loader.equals("neoforge") ? "/libraries/net/neoforged/neoforge" : "/libraries/net/minecraftforge/forge";
        String best = null;
        for (ServerFiles.FileInfo f : fs.list(s.name + lib)) {
          if (f.dir() && (best == null || compareVersions(stripMc(f.name()), stripMc(best)) > 0)) {
            best = f.name();
          }
        }
        if (best != null) {
          return stripMc(best);
        }
      }
    } catch (IOException | RuntimeException e) {
      // unten
    }
    try {
      return api.loaderVersion(m.loader, m.mcVersion);
    } catch (IOException e) {
      return null;
    }
  }

  /** Vergleicht "21.1.77" mit "21.1.200" zahlenweise. */
  public static int compareVersions(String a, String b) {
    String[] x = a.split("[.\\-+]");
    String[] y = b.split("[.\\-+]");
    for (int i = 0; i < Math.max(x.length, y.length); i++) {
      long p = i < x.length && x[i].matches("\\d{1,9}") ? Long.parseLong(x[i]) : -1;
      long q = i < y.length && y[i].matches("\\d{1,9}") ? Long.parseLong(y[i]) : -1;
      if (p != q) {
        return Long.compare(p, q);
      }
    }
    return 0;
  }

  /** Forge-Ordner heißen "1.20.1-47.3.0" → "47.3.0". */
  public static String stripMc(String v) {
    int i = v.indexOf('-');
    return i > 0 && v.substring(0, i).startsWith("1.") ? v.substring(i + 1) : v;
  }

  private Path cached(Entry e) throws IOException {
    Path d = cache.resolve(e.slug());
    Path f = d.resolve(e.file());
    if (Files.exists(f) && (e.sha1() == null || e.sha1().equalsIgnoreCase(PluginPacks.sha1(f)))) {
      return f;
    }
    Files.createDirectories(d);
    Path tmp = d.resolve(e.file() + ".part");
    api.download(e.url(), tmp);
    if (e.sha1() != null && !e.sha1().equalsIgnoreCase(PluginPacks.sha1(tmp))) {
      Files.deleteIfExists(tmp);
      throw new IOException(I18n.tr("modpackcreator.pruefsumme_von_stimmt_nicht", "file", e.file()));
    }
    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
    return f;
  }

  // ---------------------------------------------------------------- Client-Pack (.mrpack)

  /** Neuer Geheim-Link (der alte funktioniert dann nicht mehr). */
  public synchronized String newToken(String server) throws IOException {
    Manifest m = get(server);
    m.token = HexFormat.of().formatHex(randomBytes());
    save(m);
    return export.link(m);
  }

  /** Für Dashboard und /mc info. */
  public Map<String, Object> view(String server) throws IOException {
    Manifest m = get(server);
    Map<String, Object> out = m.json();
    out.remove("token");
    out.put("link", export.link(m));
    out.put("fileName", export.fileName(m));
    out.put("configs", configs(m.server));
    out.put("loaderLabel", label(m.loader));
    out.put("managed", SERVER_MANAGED);
    return out;
  }

  // ---------------------------------------------------------------- Modrinth


  public MrpackExport export() {
    return export;
  }
}
