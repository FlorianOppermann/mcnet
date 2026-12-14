package de.oppermann.mcnet.content;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.FakeVelocity;
import de.oppermann.mcnet.testsupport.TestSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** 0.19: Plugin-/Mod-Pakete (Katalog, eigene Pakete, Abgleich beim Start, Zwischenspeicher). */
public class PluginPacksTest {

  /**
   * Modrinth-Attrappe: jedes Projekt gibt es in Version "ver" für alle Loader; ledger braucht fabric-language-kotlin.
   */
  public static final class Fake implements PluginPacks.Source {
    volatile String ver = "1.0";
    final AtomicBoolean offline = new AtomicBoolean();
    final AtomicInteger downloads = new AtomicInteger();
    final Set<String> missing = new java.util.concurrent.CopyOnWriteArraySet<>();

    @Override
    public PluginPacks.Resolved resolve(String project, List<String> loaders, String gv) throws IOException {
      if (offline.get()) {
        throw new IOException("offline");
      }
      if (missing.contains(project)) {
        return null;
      }
      String slug = project.equals("P_FLK") ? "fabric-language-kotlin" : project;
      List<String> deps = slug.equals("ledger") ? List.of("P_FLK") : List.of();
      String file = slug + "-" + ver + ".jar";
      try {
        String sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1")
            .digest(("jar:" + file).getBytes(StandardCharsets.UTF_8)));
        return new PluginPacks.Resolved("id-" + slug, slug, file, "https://cdn.example/" + file, sha, deps);
      } catch (java.security.NoSuchAlgorithmException e) {
        throw new IOException(e);
      }
    }

    @Override
    public void download(PluginPacks.Resolved r, Path target) throws IOException {
      downloads.incrementAndGet();
      Files.writeString(target, "jar:" + r.file());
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

  @Test
  void syncsPacksOnStart() throws Exception {
    // ------------------------------------------------------------ Katalog & eigene Pakete
    Path data = Files.createTempDirectory("data");
    PluginPacks pk = new PluginPacks(data, TestSupport.LOG);
    Fake fake = new Fake();
    pk.source = fake;
    assertTrue(pk.all().stream().map(PluginPacks.Pack::id).toList().equals(List.of("performance", "komfort", "bauen", "admin", "economy")),
        "eingebaute Pakete");
    assertTrue(PluginPacks.normalizeSlugs(List.of("Chunky, https://modrinth.com/plugin/simple-voice-chat/versions\nlithium lithium"))
        .equals(List.of("chunky", "simple-voice-chat", "lithium")), "Namen und Links, doppelte raus");
    assertTrue(TestSupport.errorOf(() -> PluginPacks.normalizeSlugs(List.of("rm -rf /"))) != null, "Unsinn abgelehnt");
    assertTrue(PluginPacks.idFor("Survival Bäsis!").equals("survival-baesis"), "ID aus dem Namen: " + PluginPacks.idFor("Survival Bäsis!"));
    PluginPacks.Pack own = pk.saveCustom("Survival Basis", "Voice + Sitzen", List.of("simple-voice-chat", "gsit"), null);
    assertTrue(own.id().equals("survival-basis") && !own.builtin(), "eigenes Paket angelegt");
    assertTrue(TestSupport.errorOf(() -> pk.saveCustom("Survival Basis", "", List.of("x1"), null)) != null, "gleicher Name abgelehnt");
    assertTrue(TestSupport.errorOf(() -> pk.saveCustom("Neu", "", List.of(), null)) != null, "leeres Paket abgelehnt");
    assertTrue(TestSupport.errorOf(() -> { pk.deleteCustom("komfort"); return null; }) != null, "eingebautes nicht löschbar");
    PluginPacks again = new PluginPacks(data, TestSupport.LOG);
    assertTrue(again.get("survival-basis") != null && again.get("survival-basis").items().get("any").equals(List.of("simple-voice-chat", "gsit")),
        "eigene Pakete gespeichert");
    pk.saveCustom("Survival Basis", "neu", List.of("simple-voice-chat"), "survival-basis");
    assertTrue(pk.get("survival-basis").items().get("any").equals(List.of("simple-voice-chat")), "eigenes Paket geändert");

    // ------------------------------------------------------------ Plattformen
    ManagedServer paper = new ManagedServer("x", ServerType.PAPER, "1.21.4", "2G", "F", 1);
    ManagedServer fabric = new ManagedServer("y", ServerType.FABRIC, "1.21.4", "2G", "F", 1);
    ManagedServer neo = new ManagedServer("z", ServerType.NEOFORGE, "1.21.1", "2G", "F", 1);
    neo.loader = "neoforge";
    ManagedServer van = new ManagedServer("v", ServerType.CUSTOM, "26.4", "2G", "F", 1);
    van.options.put("jarkind", "direct");
    van.options.put("jarsoftware", "Vanilla");
    assertTrue("plugin".equals(PluginPacks.platform(paper)) && "fabric".equals(PluginPacks.platform(fabric)) && "neoforge".equals(PluginPacks.platform(neo))
        && PluginPacks.platform(van) == null, "Plattform je Server-Typ");
    assertTrue(PluginPacks.itemsFor(PluginPacks.builtin("komfort"), paper).contains("essentialsx")
        && PluginPacks.itemsFor(PluginPacks.builtin("komfort"), fabric).contains("essential-commands")
        && PluginPacks.itemsFor(PluginPacks.builtin("performance"), paper).isEmpty()
        && PluginPacks.itemsFor(PluginPacks.builtin("performance"), fabric).contains("lithium"), "Paket-Inhalt je Plattform");
    assertTrue(PluginPacks.itemsFor(pk.get("survival-basis"), neo).equals(List.of("simple-voice-chat")), "eigene Pakete überall gleich");

    // ------------------------------------------------------------ Abgleich über den Manager
    Path localServers = Files.createTempDirectory("local");
    FakeDocker docker = new FakeDocker(localServers);
    ProxyServer px = FakeVelocity.proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "6", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    mgr.setEvents((t, l) -> { });
    mgr.setPacks(pk);
    mgr.sync();

    String bad = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("q", ServerType.PAPER, "1.21.4", "2G", "F",
        Map.of("packs", "komfort,gibtsnicht"))); return null; });
    assertTrue(bad != null && bad.contains("gibtsnicht"), "unbekanntes Paket beim Erstellen abgelehnt");
    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "Florian",
        Map.of("packs", "komfort")), m -> { }).get(60, TimeUnit.SECONDS);
    Path plugins = localServers.resolve("survival/plugins");
    assertTrue(files(plugins).equals(Set.of("essentialsx-1.0.jar", "luckperms-1.0.jar", "tab-was-taken-1.0.jar")),
        "packs=komfort beim Erstellen: " + files(plugins));
    assertTrue(st.serverPacks("survival").equals(Set.of("komfort")) && st.packFiles("survival").size() == 3
        && !mgr.get("survival").options.containsKey("packs"), "Zustand gemerkt, nicht im Container-Label");
    assertTrue(Files.readString(plugins.resolve("luckperms-1.0.jar")).equals("jar:luckperms-1.0.jar"), "Datei aus dem Zwischenspeicher");
    int dl = fake.downloads.get();

    // zweiter Server mit fremdem LuckPerms: wird nicht doppelt gelegt und nicht gelöscht
    mgr.creator().create(new ServerManager.CreateRequest("kreativ", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    Path p2 = localServers.resolve("kreativ/plugins");
    Files.createDirectories(p2);
    Files.writeString(p2.resolve("LuckPerms-Bukkit-5.4.jar"), "eigen");
    PluginPacks.Report r = mgr.plugins().setPack("kreativ", "komfort", true, m -> { }).get(30, TimeUnit.SECONDS);
    assertTrue(files(p2).equals(Set.of("LuckPerms-Bukkit-5.4.jar", "essentialsx-1.0.jar", "tab-was-taken-1.0.jar")),
        "vorhandenes LuckPerms nicht doppelt: " + files(p2));
    assertTrue(fake.downloads.get() == dl, "zweiter Server nutzt den Zwischenspeicher (keine neuen Downloads)");
    assertTrue(r.added().size() == 2, "Bericht: " + r.text());
    mgr.plugins().setPack("kreativ", "komfort", false, m -> { }).get(30, TimeUnit.SECONDS);
    assertTrue(files(p2).equals(Set.of("LuckPerms-Bukkit-5.4.jar")), "ausgeschaltet: nur eigene Dateien entfernt " + files(p2));
    assertTrue(TestSupport.errorOf(() -> mgr.plugins().setPack("kreativ", "komfort", false, m -> { })) != null, "schon aus → Hinweis");

    // Update beim nächsten Start
    fake.ver = "1.1";
    pk.clearResolveCache();
    mgr.lifecycle().stop("survival", "test").get(30, TimeUnit.SECONDS);
    mgr.lifecycle().ensureRunning("survival").get(60, TimeUnit.SECONDS);
    assertTrue(files(plugins).equals(Set.of("essentialsx-1.1.jar", "luckperms-1.1.jar", "tab-was-taken-1.1.jar")),
        "beim Start auf die neueste Version: " + files(plugins));

    // offline: nichts wird entfernt
    fake.offline.set(true);
    pk.clearResolveCache();
    PluginPacks.Report off = mgr.plugins().syncPacks(mgr.get("survival"), m -> { });
    assertTrue(files(plugins).size() == 3 && off != null && !off.changed(), "Modrinth weg: alles bleibt liegen");
    fake.offline.set(false);

    // keine Version für diese Minecraft-Version
    fake.missing.add("tab-was-taken");
    pk.clearResolveCache();
    PluginPacks.Report miss = mgr.plugins().syncPacks(mgr.get("survival"), m -> { });
    assertTrue(miss.skipped().stream().anyMatch(x -> x.startsWith("tab-was-taken")) && files(plugins).contains("tab-was-taken-1.1.jar"),
        "ohne passende Version übersprungen, alte Datei bleibt: " + miss.text());
    fake.missing.clear();

    // Fabric: Pflicht-Abhängigkeiten kommen mit
    mgr.creator().create(new ServerManager.CreateRequest("modded", ServerType.FABRIC, "1.21.4", "2G", "Florian",
        Map.of("packs", "bauen")), m -> { }).get(60, TimeUnit.SECONDS);
    Set<String> mods = files(localServers.resolve("modded/mods"));
    assertTrue(mods.containsAll(Set.of("worldedit-1.1.jar", "ledger-1.1.jar", "flan-1.1.jar", "fabric-language-kotlin-1.1.jar")),
        "Fabric-Paket samt Abhängigkeit: " + mods);
    mgr.plugins().setPack("modded", "bauen", false, m -> { }).get(30, TimeUnit.SECONDS);
    assertTrue(files(localServers.resolve("modded/mods")).stream().noneMatch(f -> f.startsWith("ledger") || f.startsWith("fabric-language")),
        "Abhängigkeit wird mit entfernt");

    // Klonen übernimmt Pakete
    mgr.lifecycle().stop("survival", "test").get(30, TimeUnit.SECONDS);
    mgr.cloneServer("survival", "survival2", "Florian", m -> { }).get(60, TimeUnit.SECONDS);
    assertTrue(st.serverPacks("survival2").equals(Set.of("komfort")) && st.packFiles("survival2").size() == 3
        && files(localServers.resolve("survival2/plugins")).size() == 3, "Klon übernimmt Pakete ohne Doppelte");

    // Vanilla-Jar kann nichts laden
    assertTrue(PluginPacks.itemsFor(PluginPacks.builtin("komfort"), van).isEmpty(), "Vanilla-Jar bekommt nichts");

    // Audit
    String[] au = McCommand.auditEntry("packs", new String[] {"packs", "survival", "on", "komfort"});
    assertTrue(au != null && au[0].equals("packs on") && au[1].equals("survival") && au[2].equals("komfort"), "Audit: an");
    assertTrue(McCommand.auditEntry("packs", new String[] {"packs", "survival"}) == null, "Audit: nur Anzeige zählt nicht");

  }
}
