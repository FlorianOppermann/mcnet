package de.oppermann.mcnet.content;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;

/**
 * Plugin-/Mod-Pakete zum An- und Ausschalten: eingebaute (Performance, Komfort, Bauen) und eigene.
 * Was ein Paket auf einem Server bedeutet, hängt von dessen Plattform ab (Paper-Plugins, Fabric-,
 * NeoForge- oder Forge-Mods). Beim Start eines Servers holt mcnet die neueste passende Version von
 * Modrinth (samt Pflicht-Abhängigkeiten) in einen gemeinsamen Zwischenspeicher und legt sie in
 * plugins/ bzw. mods/; abgeschaltete Pakete räumt es wieder weg – aber nur Dateien, die es selbst
 * hingelegt hat.
 */
public final class PluginPacks {

  /**
   * Paket: für eingebaute Plattform → Projekte; für eigene "any" → Projekte. Bei mitgelieferten Paketen kommen Name und
   * Beschreibung aus der Sprachdatei (pack.&lt;id&gt;.*).
   */
  public record Pack(String id, String name, String description, boolean builtin, Map<String, List<String>> items) {
    @Override
    public String name() {
      return builtin ? I18n.tr("pack." + id + ".name") : name;
    }

    @Override
    public String description() {
      return builtin ? I18n.tr("pack." + id + ".description") : description;
    }

    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("name", name());
      m.put("description", description());
      m.put("builtin", builtin);
      m.put("items", items);
      return m;
    }
  }

  /** Aufgelöste Modrinth-Version: Projekt, Datei, Download, SHA-1, Pflicht-Abhängigkeiten (Projekt-IDs). */
  public record Resolved(String projectId, String slug, String file, String url, String sha1, List<String> deps) {
  }

  /** Für Tests ersetzbar: Modrinth-Zugriff. resolve → null, wenn es keine passende Version gibt. */
  public interface Source {
    Resolved resolve(String project, List<String> loaders, String gameVersion) throws IOException;

    void download(Resolved r, Path target) throws IOException;
  }

  static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{1,31}");
  static final Pattern SLUG = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{1,63}");
  private static final Pattern MODRINTH_LINK = Pattern.compile(
      "https?://(?:www\\.)?modrinth\\.com/(?:mod|plugin|datapack|project)/([A-Za-z0-9_.-]+).*");

  /** Projekte mit diesem Vorsatz liegen im Velocity-Jar (bundled/mcnet-&lt;id&gt;.jar) statt auf Modrinth. */
  static final String BUNDLED = "mcnet:";

  static final List<Pack> BUILTIN = List.of(
      new Pack("performance", null, null, true,
          platforms(List.of(), List.of("spark", "lithium", "ferrite-core", "modernfix", "krypton"),
              List.of("spark", "lithium", "ferrite-core", "modernfix"), List.of("spark", "ferrite-core", "modernfix"))),
      new Pack("komfort", null, null, true,
          platforms(List.of("essentialsx", "luckperms", "tab-was-taken"),
              List.of("essential-commands", "luckperms", "tab-was-taken"),
              List.of("luckperms", "tab-was-taken"), List.of("luckperms", "tab-was-taken"))),
      new Pack("bauen", null, null, true,
          platforms(List.of("worldedit", "coreprotect", "griefprevention"),
              List.of("worldedit", "ledger", "flan"), List.of("worldedit", "flan"), List.of("worldedit", "flan"))),
      // mitgelieferte mcnet-Plugins (nur Paper/Purpur ab 1.21)
      new Pack("admin", null, null, true, platforms(List.of(BUNDLED + "admin"), List.of(), List.of(), List.of())),
      new Pack("economy", null, null, true,
          platforms(List.of(BUNDLED + "economy", "vaultunlocked"), List.of(), List.of(), List.of())));


  private static Map<String, List<String>> platforms(List<String> plugin, List<String> fabric,
      List<String> neoforge, List<String> forge) {
    Map<String, List<String>> m = new LinkedHashMap<>();
    m.put("plugin", plugin);
    m.put("fabric", fabric);
    m.put("neoforge", neoforge);
    m.put("forge", forge);
    return m;
  }

  private final Path file;
  private final Path cache;
  private final Logger log;
  private final Map<String, Pack> custom = new TreeMap<>();
  private final Map<String, Object[]> resolveCache = new ConcurrentHashMap<>();
  public volatile Source source = new ModrinthSource();

  public PluginPacks(Path dataDir, Logger log) {
    this.file = dataDir.resolve("packs.json");
    this.cache = dataDir.resolve("plugin-cache");
    this.log = log;
    load();
  }

  // ---------------------------------------------------------------- Katalog

  private synchronized void load() {
    if (!Files.exists(file)) {
      return;
    }
    try {
      for (Object o : Json.arr(Json.obj(Json.parse(Files.readString(file))).get("packs"))) {
        Map<String, Object> p = Json.obj(o);
        String id = Json.str(p, "id");
        if (id == null || !ID.matcher(id).matches() || builtin(id) != null) {
          continue;
        }
        List<String> slugs = new ArrayList<>();
        for (Object s : Json.arr(p.get("slugs"))) {
          slugs.add(String.valueOf(s));
        }
        custom.put(id, new Pack(id, Json.str(p, "name"), String.valueOf(p.getOrDefault("description", "")), false,
            Map.of("any", List.copyOf(slugs))));
      }
    } catch (IOException | RuntimeException e) {
      log.warn("packs.json unlesbar: " + e.getMessage());
    }
  }

  private synchronized void save() {
    List<Object> out = new ArrayList<>();
    for (Pack p : custom.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", p.id());
      m.put("name", p.name());
      m.put("description", p.description());
      m.put("slugs", p.items().get("any"));
      out.add(m);
    }
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling("packs.json.tmp");
      Files.writeString(tmp, Json.write(Map.of("packs", out)), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      log.warn("packs.json nicht gespeichert: " + e.getMessage());
    }
  }

  public static Pack builtin(String id) {
    return BUILTIN.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
  }

  public synchronized List<Pack> all() {
    List<Pack> l = new ArrayList<>(BUILTIN);
    l.addAll(custom.values());
    return l;
  }

  public synchronized Pack get(String id) {
    Pack b = builtin(id);
    return b != null ? b : custom.get(id);
  }

  /** Eigenes Paket anlegen oder ändern; slugs = Modrinth-Namen oder -Links. */
  public synchronized Pack saveCustom(String name, String description, List<String> slugs, String existingId) {
    if (name == null || name.isBlank() || name.length() > 40) {
      throw new UserException(I18n.tr("pluginpacks.name_fehlt_oder_ist_zu"));
    }
    String id = existingId != null ? existingId : idFor(name);
    if (builtin(id) != null) {
      throw new UserException(I18n.tr("pluginpacks.eingebaute_pakete_lassen_sich_nicht"));
    }
    if (existingId != null && !custom.containsKey(existingId)) {
      throw new UserException(I18n.tr("pluginpacks.paket_gibt_es_nicht", "existingId", existingId));
    }
    if (existingId == null && custom.containsKey(id)) {
      throw new UserException(I18n.tr("pluginpacks.paket_mit_dem_namen_gibt"));
    }
    List<String> clean = normalizeSlugs(slugs);
    if (clean.isEmpty()) {
      throw new UserException(I18n.tr("pluginpacks.paket_braucht_mindestens_plugin_bzw"));
    }
    String desc = description == null ? "" : description.strip();
    if (desc.length() > 200) {
      desc = desc.substring(0, 200);
    }
    Pack p = new Pack(id, name.strip(), desc, false, Map.of("any", clean));
    custom.put(id, p);
    save();
    return p;
  }

  public synchronized void deleteCustom(String id) {
    if (builtin(id) != null) {
      throw new UserException(I18n.tr("pluginpacks.eingebaute_pakete_lassen_sich_nicht_2"));
    }
    if (custom.remove(id) == null) {
      throw new UserException(I18n.tr("pluginpacks.paket_gibt_es_nicht_2", "id", id));
    }
    save();
  }

  public static String idFor(String name) {
    String id = name.toLowerCase(Locale.ROOT).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
        .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
    if (id.length() > 32) {
      id = id.substring(0, 32).replaceAll("-+$", "");
    }
    if (!ID.matcher(id).matches()) {
      throw new UserException(I18n.tr("pluginpacks.name_braucht_mindestens_zwei_buchstaben"));
    }
    return id;
  }

  public static List<String> normalizeSlugs(List<String> in) {
    Set<String> out = new LinkedHashSet<>();
    for (String raw : in == null ? List.<String>of() : in) {
      for (String part : raw.split("[,;\\s]+")) {
        String s = part.strip();
        if (s.isEmpty()) {
          continue;
        }
        Matcher m = MODRINTH_LINK.matcher(s);
        if (m.matches()) {
          s = m.group(1);
        }
        if (!SLUG.matcher(s).matches()) {
          throw new UserException(I18n.tr("pluginpacks.kein_modrinth_name", "s", s));
        }
        out.add(s.toLowerCase(Locale.ROOT));
      }
    }
    if (out.size() > 40) {
      throw new UserException(I18n.tr("pluginpacks.hoechstens_40_eintraege_je_paket"));
    }
    return List.copyOf(out);
  }

  // ---------------------------------------------------------------- Plattform eines Servers

  /** "plugin", "fabric", "neoforge", "forge" oder null (Vanilla-Jar ohne Plugin-Unterstützung). */
  public static String platform(ManagedServer s) {
    if (PluginBrowser.usesPlugins(s)) {
      return "plugin";
    }
    if (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC) {
      return "fabric";
    }
    if (s.type == ServerType.CUSTOM) {
      return null;
    }
    String l = s.loader == null ? (s.type == ServerType.FORGE ? "forge" : "neoforge") : s.loader;
    return switch (l) {
      case "fabric" -> "fabric";
      case "forge" -> "forge";
      default -> "neoforge";
    };
  }

  /** Projekte eines Pakets für diesen Server (leer = auf dieser Plattform nichts nötig). */
  public static List<String> itemsFor(Pack p, ManagedServer s) {
    String pf = platform(s);
    if (pf == null) {
      return List.of();
    }
    List<String> l = p.builtin() ? p.items().get(pf) : p.items().get("any");
    return l == null ? List.of() : l;
  }

  // ---------------------------------------------------------------- Abgleich

  /** Ergebnis eines Abgleichs. */
  public record Report(List<String> added, List<String> updated, List<String> removed, List<String> skipped) {
    public boolean changed() {
      return !added.isEmpty() || !updated.isEmpty() || !removed.isEmpty();
    }

    public String text() {
      List<String> parts = new ArrayList<>();
      if (!added.isEmpty()) {
        parts.add(I18n.tr("pluginpacks.neu", "join", String.join(", ", added)));
      }
      if (!updated.isEmpty()) {
        parts.add(I18n.tr("pluginpacks.aktualisiert", "join", String.join(", ", updated)));
      }
      if (!removed.isEmpty()) {
        parts.add(I18n.tr("pluginpacks.entfernt", "join", String.join(", ", removed)));
      }
      if (!skipped.isEmpty()) {
        parts.add(I18n.tr("pluginpacks.uebersprungen", "join", String.join(", ", skipped)));
      }
      return parts.isEmpty() ? I18n.tr("pluginpacks.alles_aktuell") : String.join(" · ", parts);
    }
  }

  /**
   * Bringt plugins/ bzw. mods/ des Servers auf den Stand der eingeschalteten Pakete.
   * installed: Projekt → Dateiname der von mcnet gelegten Dateien (wird angepasst).
   */
  public Report sync(ManagedServer s, ServerFiles fs, Set<String> enabled, Map<String, String> installed,
      String gameVersion, Consumer<String> progress) throws IOException {
    List<String> added = new ArrayList<>();
    List<String> updated = new ArrayList<>();
    List<String> removed = new ArrayList<>();
    List<String> skipped = new ArrayList<>();
    String folder = s.name + "/" + PluginBrowser.folder(s);
    List<String> loaders = PluginBrowser.loaders(s);
    Set<String> present = new java.util.HashSet<>();
    for (ServerFiles.FileInfo f : fs.list(folder)) {
      if (!f.dir()) {
        present.add(f.name());
      }
    }
    // gewünschte Projekte inkl. Pflicht-Abhängigkeiten auflösen
    Map<String, Resolved> wanted = new LinkedHashMap<>();
    Deque<String> todo = new ArrayDeque<>();
    for (String id : enabled) {
      Pack p = get(id);
      if (p != null) {
        todo.addAll(itemsFor(p, s));
      }
    }
    Set<String> seen = new java.util.HashSet<>();
    while (!todo.isEmpty()) {
      String proj = todo.poll();
      if (!seen.add(proj)) {
        continue;
      }
      Resolved r;
      try {
        r = resolve(proj, loaders, gameVersion);
      } catch (IOException e) {
        // offline: was schon liegt, bleibt
        String have = installed.get(proj);
        if (have != null && present.contains(have)) {
          continue;
        }
        skipped.add(I18n.tr("pluginpacks.modrinth_nicht_erreichbar", "proj", proj));
        continue;
      }
      if (r == null) {
        skipped.add(I18n.tr("pluginpacks.keine_version_fuer", "proj", proj, "value", (gameVersion == null ? String.join("/", loaders)
            : gameVersion)));
        continue;
      }
      wanted.put(r.slug(), r);
      seen.add(r.slug());
      seen.add(r.projectId());
      for (String d : r.deps()) {
        todo.add(d);
      }
    }
    // hinlegen
    for (Resolved r : wanted.values()) {
      String have = installed.get(r.slug());
      if (r.file().equals(have) && present.contains(have)) {
        continue;
      }
      if (have == null && foreign(present, r.slug(), r.file())) {
        continue; // liegt schon (Modpack, von Hand) – nicht doppelt hinlegen
      }
      Path cached = cached(r);
      Path stage = Files.createTempDirectory("mcnet-pack-");
      try {
        Files.copy(cached, stage.resolve(r.file()));
        fs.push(stage, folder);
      } finally {
        ServerManager.deleteRecursively(stage);
      }
      if (have != null && !have.equals(r.file()) && present.contains(have)) {
        fs.delete(folder + "/" + have);
        updated.add(r.slug());
      } else {
        added.add(r.slug());
      }
      installed.put(r.slug(), r.file());
      progress.accept((have == null ? "+ " : "↑ ") + r.file());
    }
    // abgeschaltete wegräumen (nur eigene Dateien)
    for (String slug : List.copyOf(installed.keySet())) {
      if (wanted.containsKey(slug) || skippedOffline(skipped, slug)) {
        continue;
      }
      if (seen.contains(slug) && !wanted.containsKey(slug)) {
        continue; // gewollt, aber gerade nicht auflösbar → liegen lassen
      }
      String f = installed.remove(slug);
      if (f != null && present.contains(f)) {
        fs.delete(folder + "/" + f);
        removed.add(slug);
        progress.accept("- " + f);
      }
    }
    return new Report(added, updated, removed, skipped);
  }

  private static boolean skippedOffline(List<String> skipped, String slug) {
    return skipped.stream().anyMatch(x -> x.startsWith(slug + " "));
  }

  /** Liegt schon eine Datei dieses Projekts, die mcnet nicht hingelegt hat (Modpack, von Hand)? */
  static boolean foreign(Set<String> present, String slug, String file) {
    String key = norm(slug);
    for (String p : present) {
      if (p.equals(file) || (norm(p).startsWith(key) && p.endsWith(".jar"))) {
        return true;
      }
    }
    return false;
  }

  private static String norm(String s) {
    return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
  }

  private Resolved resolve(String project, List<String> loaders, String gameVersion) throws IOException {
    String key = project + "|" + String.join(",", loaders) + "|" + gameVersion;
    Object[] hit = resolveCache.get(key);
    if (hit != null && System.currentTimeMillis() - (long) hit[0] < 6 * 3600_000L) {
      return (Resolved) hit[1];
    }
    Resolved r = project.startsWith(BUNDLED) ? bundled(project.substring(BUNDLED.length()), loaders, gameVersion)
        : source.resolve(project, loaders, gameVersion);
    resolveCache.put(key, new Object[] {System.currentTimeMillis(), r});
    return r;
  }

  /** Für Tests: aufgelöste Versionen vergessen (sonst 6 h gemerkt). */
  public void clearResolveCache() {
    resolveCache.clear();
  }

  /** Datei aus dem Zwischenspeicher (lädt sie beim ersten Mal und prüft SHA-1). */
  Path cached(Resolved r) throws IOException {
    Path dir = cache.resolve(r.slug());
    Path f = dir.resolve(r.file());
    if (Files.exists(f) && (r.sha1() == null || r.sha1().equalsIgnoreCase(sha1(f)))) {
      return f;
    }
    Files.createDirectories(dir);
    Path tmp = dir.resolve(r.file() + ".part");
    if (r.url().startsWith(BUNDLED)) {
      try (InputStream in = bundledJar(r.slug())) {
        Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
      }
    } else {
      source.download(r, tmp);
    }
    if (r.sha1() != null && !r.sha1().equalsIgnoreCase(sha1(tmp))) {
      Files.deleteIfExists(tmp);
      throw new IOException(I18n.tr("pluginpacks.pruefsumme_von_stimmt_nicht", "file", r.file()));
    }
    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
    return f;
  }

  // ---------------------------------------------------------------- mitgelieferte Plugins

  /** Version der mitgelieferten Plugins (= mcnet-Version; Tests setzen sie selbst). */
  static volatile String bundledVersion = de.oppermann.mcnet.BuildConstants.VERSION;

  /** Liest bundled/&lt;slug&gt;.jar aus dem Velocity-Jar (null = nicht mitgeliefert). */
  static InputStream bundledJar(String slug) {
    return PluginPacks.class.getClassLoader().getResourceAsStream("bundled/" + slug + ".jar");
  }

  /**
   * Mitgeliefertes mcnet-Plugin: nur für Paper/Purpur ab Minecraft 1.21 (Java 21). Der Dateiname trägt
   * die mcnet-Version, damit ein Update das alte Jar ersetzt.
   */
  static Resolved bundled(String id, List<String> loaders, String gameVersion) throws IOException {
    if (!loaders.contains("paper") || !atLeast121(gameVersion)) {
      return null;
    }
    String slug = "mcnet-" + id;
    byte[] data;
    try (InputStream in = bundledJar(slug)) {
      if (in == null) {
        return null;
      }
      data = in.readAllBytes();
    }
    String sha;
    try {
      sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IOException(e);
    }
    return new Resolved(slug, slug, slug + "-" + bundledVersion + ".jar", BUNDLED + slug, sha, List.of());
  }

  /** "latest"/null, 1.21.x und die Jahresversionen (26.x) – alles ab 1.21. */
  static boolean atLeast121(String v) {
    if (v == null || v.isBlank() || v.equalsIgnoreCase("latest")) {
      return true;
    }
    String[] p = v.split("[.\\-]");
    try {
      int major = Integer.parseInt(p[0]);
      if (major != 1) {
        return major > 1;
      }
      return p.length > 1 && Integer.parseInt(p[1]) >= 21;
    } catch (NumberFormatException e) {
      return true;
    }
  }

  static String sha1(Path f) throws IOException {
    try (InputStream in = Files.newInputStream(f)) {
      MessageDigest md = MessageDigest.getInstance("SHA-1");
      byte[] buf = new byte[65536];
      int n;
      while ((n = in.read(buf)) > 0) {
        md.update(buf, 0, n);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IOException(e);
    }
  }

  // ---------------------------------------------------------------- Modrinth

  static final class ModrinthSource implements Source {
    @Override
    public Resolved resolve(String project, List<String> loaders, String gameVersion) throws IOException {
      String q = "?loaders=" + ModpackInstaller.enc(Json.write(loaders))
          + (gameVersion == null ? "" : "&game_versions=" + ModpackInstaller.enc("[\"" + gameVersion + "\"]"));
      String body = get("https://api.modrinth.com/v2/project/" + ModpackInstaller.enc(project) + "/version" + q);
      if (body == null) {
        return null; // Projekt gibt es nicht
      }
      Map<String, Object> pick = null;
      for (Object o : Json.arr(Json.parse(body))) { // neueste zuerst, Release bevorzugt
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
        String pid = Json.str(d, "project_id");
        if ("required".equals(d.get("dependency_type")) && pid != null) {
          deps.add(pid);
        }
      }
      String projectId = Json.str(pick, "project_id");
      String slug = project;
      if (!SLUG.matcher(project).matches() || project.equals(projectId)) {
        String pj = get("https://api.modrinth.com/v2/project/" + ModpackInstaller.enc(project));
        if (pj != null) {
          slug = Json.str(Json.obj(Json.parse(pj)), "slug");
        }
      }
      String name = Path.of(String.valueOf(file.get("filename"))).getFileName().toString();
      String sha1 = Json.str(Json.obj(file.get("hashes")), "sha1");
      return new Resolved(projectId, slug == null ? project : slug.toLowerCase(Locale.ROOT), name,
          String.valueOf(file.get("url")), sha1, deps);
    }

    @Override
    public void download(Resolved r, Path target) throws IOException {
      try {
        HttpResponse<InputStream> res = ModpackInstaller.HTTP.send(HttpRequest.newBuilder(URI.create(r.url()))
            .header("User-Agent", ModpackInstaller.UA).timeout(Duration.ofMinutes(3)).build(),
            HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) {
          res.body().close();
          throw new IOException(I18n.tr("pluginpacks.download_von_http", "file", r.file(), "statusCode", res.statusCode()));
        }
        try (InputStream in = res.body()) {
          Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Abgebrochen");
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
          throw new IOException("Modrinth antwortet " + res.statusCode());
        }
        return res.body();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Abgebrochen");
      }
    }
  }
}
