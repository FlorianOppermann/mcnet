package de.oppermann.mcnet.server;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.FakeVelocity;
import de.oppermann.mcnet.testsupport.TestSupport;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/** 0.16: eigene Server-Jars (Typ custom) und Paper-Experimental-Builds. */
class CustomJarTest {

  static Path jar(Path dir, String name, Map<String, String> entries) throws IOException {
    Path p = dir.resolve(name);
    try (OutputStream o = Files.newOutputStream(p); ZipOutputStream z = new ZipOutputStream(o)) {
      z.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
      z.write("Manifest-Version: 1.0\nMain-Class: x.Main\n".getBytes(StandardCharsets.UTF_8));
      for (Map.Entry<String, String> e : entries.entrySet()) {
        z.putNextEntry(new ZipEntry(e.getKey()));
        z.write(e.getValue().getBytes(StandardCharsets.UTF_8));
      }
    }
    return p;
  }

  @SuppressWarnings("unchecked")
  static List<String> env(Map<String, Object> spec) {
    return (List<String>) spec.get("Env");
  }

  @Test
  void customJarsAndExperimentalPaper() throws Exception {
    Path tmp = Files.createTempDirectory("jars");
    Path paper = jar(tmp, "paper.jar", Map.of("io/papermc/paperclip/Paperclip.class", "x",
        "META-INF/versions.list", "abc123\tpaper-26.4\tpaper-26.4.jar\n"));
    Path purpur = jar(tmp, "purpur.jar", Map.of("io/papermc/paperclip/Main.class", "x",
        "META-INF/versions.list", "abc\tpurpur-1.21.4\tpurpur-1.21.4.jar\n"));
    Path vanilla = jar(tmp, "server.jar", Map.of("net/minecraft/bundler/Main.class", "x",
        "META-INF/versions.list", "def456\t26.4\t26.4/server-26.4.jar\n"));
    Path fabric = jar(tmp, "fabric.jar", Map.of("net/fabricmc/installer/ServerLauncher.class", "x",
        "install.properties", "fabric-loader-version=0.16.10\ngame-version=1.21.4\n"));
    Path spigot = jar(tmp, "spigot.jar", Map.of("org/bukkit/craftbukkit/Main.class", "x"));
    Path snapshot = jar(tmp, "snap.jar", Map.of("net/minecraft/bundler/Main.class", "x",
        "META-INF/versions.list", "def\t26w14a\t26w14a/server-26w14a.jar\n"));
    Path broken = tmp.resolve("broken.jar");
    Files.writeString(broken, "kein zip");

    // ------------------------------------------------------------ Erkennung
    JarInstaller.Info i = JarInstaller.inspect(paper);
    assertTrue(i.kind() == JarInstaller.Kind.PAPER && "26.4".equals(i.version()) && i.software().equals("Paper"), "Paperclip erkannt: " + i);
    i = JarInstaller.inspect(purpur);
    assertTrue(i.kind() == JarInstaller.Kind.PAPER && "1.21.4".equals(i.version()) && i.software().equals("Purpur"), "Purpur erkannt: " + i);
    i = JarInstaller.inspect(vanilla);
    assertTrue(i.kind() == JarInstaller.Kind.DIRECT && "26.4".equals(i.version()) && i.software().equals("Vanilla"), "Vanilla → Direktverbindung: " + i);
    i = JarInstaller.inspect(fabric);
    assertTrue(i.kind() == JarInstaller.Kind.FABRIC && "1.21.4".equals(i.version()), "Fabric-Launcher erkannt: " + i);
    i = JarInstaller.inspect(spigot);
    assertTrue(i.kind() == JarInstaller.Kind.DIRECT && i.software().equals("Spigot/Bukkit"), "Spigot → Direktverbindung: " + i);
    i = JarInstaller.inspect(snapshot);
    assertTrue(i.kind() == JarInstaller.Kind.DIRECT && i.version() == null, "Snapshot: Version bleibt die eingegebene");
    assertTrue(TestSupport.errorOf(() -> JarInstaller.inspect(broken)) != null, "keine Jar → Fehler");

    // ------------------------------------------------------------ jar=-Werte
    assertTrue(TestSupport.errorOf(() -> { JarInstaller.check("https://example.com/server.jar"); return null; }) == null, "https-Link ok");
    assertTrue(TestSupport.errorOf(() -> { JarInstaller.check("http://example.com/server.jar"); return null; }) != null, "http abgelehnt");
    assertTrue(TestSupport.errorOf(() -> { JarInstaller.check("upload:0123456789abcdef01234567"); return null; }) == null, "upload:<id> ok");
    assertTrue(TestSupport.errorOf(() -> { JarInstaller.check("upload:../../etc"); return null; }) != null, "upload: mit Pfad abgelehnt");
    assertTrue(TestSupport.errorOf(() -> { JarInstaller.check(null); return null; }) != null, "ohne jar= abgelehnt");

    // ------------------------------------------------------------ Zwischenablage
    Path stage = Files.createTempDirectory("stage");
    String id = JarInstaller.stage(stage, Files.newInputStream(vanilla), JarInstaller.MAX_BYTES);
    assertTrue(id.matches("[a-f0-9]{24}") && Files.exists(stage.resolve(id + ".jar")), "Upload abgelegt: " + id);
    assertTrue(JarInstaller.staged(stage, "upload:" + id) != null, "Upload wiedergefunden");
    assertTrue(TestSupport.errorOf(() -> JarInstaller.staged(stage, "upload:aaaaaaaaaaaaaaaaaaaaaaaa")) != null, "unbekannter Upload → Fehler");
    String big = TestSupport.errorOf(() -> JarInstaller.stage(stage, new ByteArrayInputStream(new byte[5000]), 1000));
    assertTrue(big != null && big.contains("zu groß"), "Größenlimit: " + big);
    String old = JarInstaller.stage(stage, Files.newInputStream(paper), JarInstaller.MAX_BYTES);
    Files.setLastModifiedTime(stage.resolve(old + ".jar"), FileTime.fromMillis(System.currentTimeMillis() - 25 * 3600_000L));
    JarInstaller.cleanup(stage);
    assertTrue(!Files.exists(stage.resolve(old + ".jar")) && Files.exists(stage.resolve(id + ".jar")), "alte Uploads werden aufgeräumt");

    // ------------------------------------------------------------ Manager
    Path localServers = Files.createTempDirectory("local");
    FakeDocker docker = new FakeDocker(localServers);
    Path homeServers = Files.createTempDirectory("home");
    FakeDocker homeDocker = new FakeDocker(homeServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px = FakeVelocity.proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "6", "MCNET_MAX_RAM", "8G"));
    assertTrue(cfg.directPortRange()[0] == 25600 && cfg.directPortRange()[1] == 25619, "Port-Bereich Standard 25600-25619");
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    mgr.setNetworkState(NetworkState.load(data.resolve("state.json"), TestSupport.LOG));
    mgr.setJarStage(stage);
    mgr.setAddressSupplier(() -> "203.0.113.10.nip.io");
    Files.writeString(data.resolve("nodes.properties"), String.join("\n",
        "homelab.docker=" + homeDocker.url(), "homelab.address=100.64.1.2", "homelab.dir=/opt/mcnet-node/servers",
        "homelab.maxram=6G", "homelab.ports=25600-25609"));
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();

    // Validierung
    String e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.FABRIC, "1.21.4", "2G", "F",
        Map.of("channel", "experimental"))); return null; });
    assertTrue(e != null && e.contains("paper"), "channel= nur bei paper: " + e);
    e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.PAPER, "26.4", "2G", "F",
        Map.of("channel", "beta"))); return null; });
    assertTrue(e != null, "channel=beta abgelehnt");
    e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.PAPER, "26.4", "2G", "F",
        Map.of("jar", "https://example.com/a.jar"))); return null; });
    assertTrue(e != null && e.contains("custom"), "jar= nur bei custom: " + e);
    e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.CUSTOM, "LATEST", "2G", "F",
        Map.of())); return null; });
    assertTrue(e != null, "custom ohne jar= abgelehnt");
    e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.CUSTOM, "LATEST", "2G", "F",
        Map.of("jar", "upload:" + id, "publicport", "25565"))); return null; });
    assertTrue(e != null && e.contains("automatisch"), "publicport= nicht von Hand: " + e);
    e = TestSupport.errorOf(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.CUSTOM, "LATEST", "2G", "F",
        Map.of("jar", "upload:" + id, "jarkind", "quark"))); return null; });
    assertTrue(e != null, "jarkind=quark abgelehnt");
    assertTrue(ServerType.parse("custom") == ServerType.CUSTOM, "Typ custom");

    // Paper experimental
    ManagedServer pe = new ManagedServer("exp", ServerType.PAPER, "26.4", "2G", "F", 1);
    pe.options.put("channel", "experimental");
    String js = Json.write(mgr.containers().buildSpec(pe, "img", pe.options));
    assertTrue(js.contains("PAPER_CHANNEL=experimental") && js.contains("TYPE=PAPER"), "Paper experimental → PAPER_CHANNEL");
    ManagedServer ps = new ManagedServer("st", ServerType.PAPER, "26.4", "2G", "F", 1);
    assertTrue(!Json.write(mgr.containers().buildSpec(ps, "img", ps.options)).contains("PAPER_CHANNEL"), "ohne channel kein PAPER_CHANNEL");

    // Vanilla-Upload → Direktverbindung
    mgr.creator().create(new ServerManager.CreateRequest("vanilla", ServerType.CUSTOM, "LATEST", "2G", "Florian",
        Map.of("jar", "upload:" + id)), m -> { }).get(60, TimeUnit.SECONDS);
    ManagedServer v = mgr.get("vanilla");
    Map<String, Object> c = docker.containers.get("mcnet-vanilla");
    assertTrue(v != null && v.running && v.direct() && "26.4".equals(v.version), "Vanilla-Server läuft, Version aus der Jar: " + (v == null ? null : v.version));
    assertTrue(Files.exists(localServers.resolve("vanilla/" + JarInstaller.FILE_NAME)), "Jar liegt im Server-Ordner");
    assertTrue(!Files.exists(stage.resolve(id + ".jar")), "Upload danach verbraucht");
    String vjs = Json.write(c);
    assertTrue(vjs.contains("TYPE=CUSTOM") && vjs.contains("CUSTOM_SERVER=/data/server-custom.jar"), "TYPE=CUSTOM + CUSTOM_SERVER");
    assertTrue(vjs.contains("ONLINE_MODE=TRUE") && !vjs.contains("ONLINE_MODE=FALSE"), "Direkt: online-mode an");
    assertTrue(vjs.contains("\"HostPort\":\"25600\""), "Direkt: Port 25600 veröffentlicht");
    assertTrue(!Files.exists(localServers.resolve("vanilla/config/paper-global.yml")), "Direkt: keine Forwarding-Konfiguration");
    assertTrue(v.publicPort() == 25600 && mgr.routing().connectAddress(v).equals("203.0.113.10.nip.io:25600"), "Adresse: " + mgr.routing().connectAddress(v));
    assertTrue("Vanilla".equals(v.options.get("jarsoftware")) && "upload".equals(v.options.get("jar")), "Optionen: " + v.options);

    // Labels überstehen einen Neustart des Proxys
    Map<String, Object> ct = new LinkedHashMap<>();
    ct.put("State", "running");
    ct.put("Labels", v.labels());
    ManagedServer back = ManagedServer.fromContainer(ct);
    assertTrue(back.direct() && back.publicPort() == 25600 && back.type == ServerType.CUSTOM, "Labels-Roundtrip Direkt-Server");

    // Paper-Jar per Upload → läuft über das Netzwerk
    String pid = JarInstaller.stage(stage, Files.newInputStream(paper), JarInstaller.MAX_BYTES);
    mgr.creator().create(new ServerManager.CreateRequest("eigenpaper", ServerType.CUSTOM, "LATEST", "2G", "Florian",
        Map.of("jar", "upload:" + pid)), m -> { }).get(60, TimeUnit.SECONDS);
    ManagedServer p = mgr.get("eigenpaper");
    String pjs = Json.write(docker.containers.get("mcnet-eigenpaper"));
    assertTrue(p.jarKind() == JarInstaller.Kind.PAPER && p.paperLike() && !p.direct(), "eigene Paper-Jar über das Netzwerk");
    assertTrue(pjs.contains("ONLINE_MODE=FALSE") && pjs.contains("USE_AIKAR_FLAGS=TRUE") && !pjs.contains("HostPort"), "Paper-Jar: Forwarding statt eigenem Port");
    String pg = Files.readString(localServers.resolve("eigenpaper/config/paper-global.yml"));
    assertTrue(pg.contains("secret: 'geheim'"), "Paper-Jar: paper-global.yml mit Secret");
    assertTrue("tps".equals(UpdateChecker.tpsCommand(p)), "Paper-Jar: /tps für die Leistungsmessung");

    // Fabric-Launcher → FabricProxy-Lite
    String fid = JarInstaller.stage(stage, Files.newInputStream(fabric), JarInstaller.MAX_BYTES);
    mgr.creator().create(new ServerManager.CreateRequest("eigenfabric", ServerType.CUSTOM, "LATEST", "2G", "Florian",
        Map.of("jar", "upload:" + fid)), m -> { }).get(60, TimeUnit.SECONDS);
    String fjs = Json.write(docker.containers.get("mcnet-eigenfabric"));
    assertTrue(fjs.contains("fabricproxy-lite") && fjs.contains("MODRINTH_LOADER=fabric") && fjs.contains("VERSION=1.21.4"), "Fabric-Jar: Proxy-Mod + Loader + Version");
    assertTrue(Files.exists(localServers.resolve("eigenfabric/config/FabricProxy-Lite.toml")), "Fabric-Jar: FabricProxy-Lite.toml");

    // Erkennung überschreiben
    String sid = JarInstaller.stage(stage, Files.newInputStream(spigot), JarInstaller.MAX_BYTES);
    mgr.creator().create(new ServerManager.CreateRequest("forced", ServerType.CUSTOM, "1.21.4", "2G", "Florian",
        Map.of("jar", "upload:" + sid, "jarkind", "paper")), m -> { }).get(60, TimeUnit.SECONDS);
    assertTrue(mgr.get("forced").jarKind() == JarInstaller.Kind.PAPER && "1.21.4".equals(mgr.get("forced").version), "jarkind=paper überschreibt die Erkennung");

    // Direkt-Server nicht auf Knoten
    String hid = JarInstaller.stage(stage, Files.newInputStream(vanilla), JarInstaller.MAX_BYTES);
    e = TestSupport.errorOf(() -> mgr.creator().create(new ServerManager.CreateRequest("heimvan", ServerType.CUSTOM, "LATEST", "2G", "Florian",
        Map.of("jar", "upload:" + hid, "node", "homelab")), m -> { }).get(60, TimeUnit.SECONDS));
    assertTrue(e != null && e.contains("Hauptserver") && !homeDocker.containers.containsKey("mcnet-heimvan"), "Direkt-Server auf Knoten abgelehnt: " + e);

    // Klonen: Jar kommt mit, neuer Port
    mgr.lifecycle().stop("vanilla", "test").get(30, TimeUnit.SECONDS);
    mgr.cloneServer("vanilla", "vanilla2", "Florian", m -> { }).get(60, TimeUnit.SECONDS);
    ManagedServer v2 = mgr.get("vanilla2");
    assertTrue(v2 != null && v2.direct() && v2.publicPort() == 25601 && "keep".equals(v2.options.get("jar")), "Klon: Direkt-Server mit Port " + (v2 == null ? 0 : v2.publicPort()));

    // Bridge-JSON für Lobby/Dashboard
    assertTrue(v.options.get("jarsoftware") != null && mgr.routing().connectAddress(v2).endsWith(":25601"), "Adresse des Klons");

  }
}
