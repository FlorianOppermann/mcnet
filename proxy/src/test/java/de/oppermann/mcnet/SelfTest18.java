package de.oppermann.mcnet;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.web.WebResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

/** 0.20: Modpack-Ersteller (Fabric/NeoForge/Forge, Client-Pack als .mrpack). */
public class SelfTest18 {
  static int fails = 0;

  static void check(boolean c, String m) {
    System.out.println((c ? "ok   " : "FAIL ") + m);
    if (!c) {
      fails++;
    }
  }

  static String sha(String algo, String s) throws Exception {
    return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance(algo).digest(s.getBytes(StandardCharsets.UTF_8)));
  }

  /** Modrinth-Attrappe. */
  public static final class Fake implements ModpackCreator.Api {
    volatile String ver = "1.0";
    // id → {slug, title, client, server, deps(comma)}
    final Map<String, String[]> projects = new HashMap<>(Map.of(
        "P_SOD", new String[] {"sodium", "Sodium", "required", "unsupported", ""},
        "P_LIT", new String[] {"lithium", "Lithium", "optional", "optional", ""},
        "P_LED", new String[] {"ledger", "Ledger", "unsupported", "required", "P_FLK,P_FAPI"},
        "P_FLK", new String[] {"fabric-language-kotlin", "Fabric Language Kotlin", "required", "required", ""},
        "P_FAPI", new String[] {"fabric-api", "Fabric API", "required", "required", ""},
        "P_FRESH", new String[] {"fresh-animations", "Fresh Animations", "required", "unsupported", ""}));

    String id(String idOrSlug) {
      if (projects.containsKey(idOrSlug)) {
        return idOrSlug;
      }
      return projects.entrySet().stream().filter(e -> e.getValue()[0].equals(idOrSlug)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    @Override
    public List<ModpackCreator.Hit> search(String query, String kind, String loader, String mc) {
      return projects.entrySet().stream().filter(e -> e.getValue()[0].contains(query))
          .map(e -> new ModpackCreator.Hit(e.getKey(), e.getValue()[0], e.getValue()[1], "", 1000,
              ModpackCreator.sideOf(e.getValue()[2], e.getValue()[3]), null)).toList();
    }

    @Override
    public ModpackCreator.Version resolve(String project, String kind, String loader, String mc) throws IOException {
      String id = id(project);
      if (id == null) {
        return null;
      }
      String slug = projects.get(id)[0];
      String file = slug + "-" + ver + (kind.equals("resourcepack") ? ".zip" : ".jar");
      String content = "jar:" + file;
      List<String> deps = projects.get(id)[4].isEmpty() ? List.of() : List.of(projects.get(id)[4].split(","));
      try {
        return new ModpackCreator.Version(id, "v-" + slug + "-" + ver, ver, file, "https://cdn.modrinth.com/data/" + id + "/" + file,
            sha("SHA-1", content), sha("SHA-512", content), content.length(), deps);
      } catch (Exception e) {
        throw new IOException(e);
      }
    }

    @Override
    public ModpackCreator.Project project(String idOrSlug) {
      String id = id(idOrSlug);
      if (id == null) {
        return null;
      }
      String[] p = projects.get(id);
      return new ModpackCreator.Project(id, p[0], p[1], p[2], p[3]);
    }

    @Override
    public void download(String url, Path target) throws IOException {
      Files.writeString(target, "jar:" + url.substring(url.lastIndexOf('/') + 1));
    }

    @Override
    public String loaderVersion(String loader, String mc) {
      return "9.9.9";
    }
  }

  static Set<String> files(Path dir) throws IOException {
    if (!Files.isDirectory(dir)) {
      return Set.of();
    }
    try (var s = Files.list(dir)) {
      return s.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new));
    }
  }

  public static void main(String[] a) throws Exception {
    check(ModpackCreator.sideOf("required", "unsupported").equals("client") && ModpackCreator.sideOf("unsupported", "required").equals("server")
        && ModpackCreator.sideOf("optional", "required").equals("both"), "Seite aus Modrinth-Angaben");
    check(ModpackCreator.stripMc("1.20.1-47.3.0").equals("47.3.0") && ModpackCreator.stripMc("21.1.77").equals("21.1.77"), "Forge-Ordnername");
    check(ModpackCreator.compareVersions("21.1.200", "21.1.77") > 0, "Versionsvergleich zahlenweise");
    check(SelfTest10.err(() -> ModpackCreator.checkConfigPath("../etc/passwd")) != null && SelfTest10.err(() -> ModpackCreator.checkConfigPath("mods/x.jar")) != null
        && ModpackCreator.checkConfigPath("/config/sodium-options.json").equals("config/sodium-options.json"), "Config-Pfade geprüft");

    Path localServers = Files.createTempDirectory("local");
    FakeDocker docker = new FakeDocker(localServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px = SelfTest10.proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "6", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, new SelfTest3.NullLogger(), cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    mgr.setNetworkState(st);
    List<String> events = new CopyOnWriteArrayList<>();
    mgr.setEvents((t, l) -> events.add(t));
    ModpackCreator mp = new ModpackCreator(mgr, data, new SelfTest3.NullLogger());
    Fake api = new Fake();
    mp.api = api;
    mp.publicBase = () -> "http://203.0.113.10.nip.io:8100/";
    mgr.setModpacks(mp);
    mgr.sync();

    mgr.create(new ServerManager.CreateRequest("paper", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    check(SelfTest10.err(() -> mp.get("paper")) != null, "Paper-Server: kein Modpack-Ersteller");
    mgr.create(new ServerManager.CreateRequest("modded", ServerType.FABRIC, "1.21.4", "4G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    Files.writeString(localServers.resolve("modded/fabric-server-mc.1.21.4-loader.0.16.10-launcher.1.0.1.jar"), "x");

    ModpackCreator.Manifest m0 = mp.get("modded");
    check(m0.loader.equals("fabric") && m0.mcVersion.equals("1.21.4") && m0.token.matches("[a-f0-9]{32}") && m0.version == 0,
        "neues Pack: Fabric 1.21.4, Geheim-Token");
    check(mp.search("modded", "lith", "mod").size() == 1, "Suche");

    // ------------------------------------------------------------ Bearbeiten
    check(mp.add("modded", "sodium", "mod").get(0).side().equals("client"), "Sodium = nur Client");
    check(mp.add("modded", "lithium", "mod").get(0).side().equals("both"), "Lithium = beide Seiten");
    List<ModpackCreator.Entry> led = mp.add("modded", "ledger", "mod");
    check(led.size() == 3 && led.get(0).side().equals("server") && led.stream().filter(ModpackCreator.Entry::auto).count() == 2,
        "Ledger (nur Server) bringt zwei Abhängigkeiten mit: " + led.stream().map(ModpackCreator.Entry::slug).toList());
    check(SelfTest10.err(() -> mp.add("modded", "lithium", "mod")).contains("schon"), "doppelt abgelehnt");
    check(SelfTest10.err(() -> mp.add("modded", "gibtsnicht", "mod")) != null, "unbekanntes Projekt");
    check(mp.add("modded", "fresh-animations", "resourcepack").get(0).side().equals("client"), "Resourcepack = Client");
    check(SelfTest10.err(() -> { mp.setSide("modded", "fresh-animations", "server"); return null; }) != null, "Resourcepack nie auf den Server");
    mp.setSide("modded", "lithium", "server");
    check(mp.get("modded").entries.get("P_LIT").side().equals("server"), "Seite änderbar");
    mp.setSide("modded", "lithium", "both");
    mp.putConfig("modded", "config/sodium-options.json", new ByteArrayInputStream("{\"q\":1}".getBytes()), 512 * 1024);
    check(mp.configs("modded").size() == 1, "Config hochgeladen");
    check(mp.get("modded").dirty, "Änderungen vorgemerkt");

    // ------------------------------------------------------------ Übernehmen
    String msg = mp.apply("modded", s -> { });
    Path mods = localServers.resolve("modded/mods");
    check(files(mods).equals(Set.of("lithium-1.0.jar", "ledger-1.0.jar", "fabric-language-kotlin-1.0.jar")),
        "Server bekommt nur Server-Mods, nicht Sodium und nicht fabric-api: " + files(mods));
    check(Files.readString(localServers.resolve("modded/config/sodium-options.json")).equals("{\"q\":1}"), "Configs auf dem Server");
    ModpackCreator.Manifest m1 = mp.get("modded");
    check(m1.version == 1 && !m1.dirty && "0.16.10".equals(m1.loaderVersion), "v1, Loader-Version aus dem Server gelesen: " + m1.loaderVersion);
    String link = mp.link(m1);
    check(link.equals("http://203.0.113.10.nip.io:8100/pack/" + m1.token + "/modded-v1.mrpack"), "Link: " + link);
    check(events.stream().anyMatch(t -> t.contains("Modpack") && t.contains("v1") && t.contains(link)), "Meldung mit Link");
    check(msg.contains("v1"), "Rückmeldung: " + msg);

    // ------------------------------------------------------------ Client-Pack
    WebResponse r = mp.serve("/pack/" + m1.token + "/egal.mrpack");
    check(r.status == 200 && r.headers.get("Content-Disposition").contains("modded-v1.mrpack"), "öffentlicher Abruf");
    Map<String, byte[]> zip = new HashMap<>();
    try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(r.body))) {
      for (var e = z.getNextEntry(); e != null; e = z.getNextEntry()) {
        zip.put(e.getName(), z.readAllBytes());
      }
    }
    Map<String, Object> index = Json.obj(Json.parse(new String(zip.get("modrinth.index.json"), StandardCharsets.UTF_8)));
    Map<String, Object> deps = Json.obj(index.get("dependencies"));
    check(index.get("formatVersion") instanceof Number && "minecraft".equals(index.get("game"))
        && "1.21.4".equals(deps.get("minecraft")) && "0.16.10".equals(deps.get("fabric-loader")), "Index: Minecraft + Fabric-Loader");
    List<Object> pf = Json.arr(index.get("files"));
    Map<String, Map<String, Object>> byPath = new HashMap<>();
    pf.forEach(o -> byPath.put(Json.str(Json.obj(o), "path"), Json.obj(o)));
    check(byPath.keySet().containsAll(Set.of("mods/sodium-1.0.jar", "mods/lithium-1.0.jar", "mods/ledger-1.0.jar",
        "mods/fabric-api-1.0.jar", "resourcepacks/fresh-animations-1.0.zip")), "alle Dateien im Pack: " + byPath.keySet());
    Map<String, Object> sodiumEnv = Json.obj(byPath.get("mods/sodium-1.0.jar").get("env"));
    Map<String, Object> ledgerEnv = Json.obj(byPath.get("mods/ledger-1.0.jar").get("env"));
    check("required".equals(sodiumEnv.get("client")) && "unsupported".equals(sodiumEnv.get("server"))
        && "unsupported".equals(ledgerEnv.get("client")), "env je Seite");
    Map<String, Object> hashes = Json.obj(byPath.get("mods/lithium-1.0.jar").get("hashes"));
    check(sha("SHA-1", "jar:lithium-1.0.jar").equals(hashes.get("sha1")) && hashes.get("sha512") != null
        && Json.arr(byPath.get("mods/lithium-1.0.jar").get("downloads")).get(0).toString().startsWith("https://cdn.modrinth.com/"),
        "Hashes und Download-Link");
    check(new String(zip.get("overrides/config/sodium-options.json")).equals("{\"q\":1}"), "Configs als overrides");
    check(mp.serve("/pack/" + "0".repeat(32) + "/x.mrpack").status == 404 && mp.serve("/pack/../x").status == 404, "falscher Link → 404");
    String old = m1.token;
    mp.newToken("modded");
    check(mp.serve("/pack/" + old + "/x.mrpack").status == 404, "neuer Link macht den alten ungültig");

    // ------------------------------------------------------------ Entfernen, Update, erneut übernehmen
    List<String> gone = mp.remove("modded", "ledger");
    check(gone.contains("ledger") && gone.contains("fabric-language-kotlin") && mp.get("modded").entries.containsKey("P_FAPI") == false,
        "Entfernen nimmt nicht mehr gebrauchte Abhängigkeiten mit: " + gone);
    api.ver = "1.1";
    List<String> changed = mp.updateAll("modded");
    check(changed.stream().anyMatch(c -> c.startsWith("lithium 1.0 → 1.1")), "Aktualisieren: " + changed);
    mp.apply("modded", s -> { });
    check(files(mods).equals(Set.of("lithium-1.1.jar")), "Server-Mods nachgezogen: " + files(mods));
    check(mp.get("modded").version == 2, "v2");
    Files.writeString(mods.resolve("eigene-mod.jar"), "x");
    mp.apply("modded", s -> { });
    check(files(mods).contains("eigene-mod.jar"), "fremde Dateien bleiben liegen");

    // ------------------------------------------------------------ Löschen
    check(mp.exists("modded"), "Pack gespeichert");
    mgr.delete("modded").get(30, TimeUnit.SECONDS);
    check(!mp.exists("modded") && !Files.exists(data.resolve("modpacks/modded")), "Server gelöscht → Pack weg");

    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
    System.exit(fails);
  }
}
