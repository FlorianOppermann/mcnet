package de.oppermann.mcnet;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** 0.16: Chunk-Vorgenerierung mit Chunky beim Erstellen. */
public class SelfTest15 {
  static int fails = 0;

  static void check(boolean c, String m) {
    System.out.println((c ? "ok   " : "FAIL ") + m);
    if (!c) {
      fails++;
    }
  }

  static String validate(ServerManager mgr, ServerType t, String v, Map<String, String> opts) {
    return SelfTest10.err(() -> {
      mgr.validate(new ServerManager.CreateRequest("x", t, v, "2G", "F", opts));
      return null;
    });
  }

  public static void main(String[] a) throws Exception {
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
    mgr.sync();

    // ------------------------------------------------------------ Prüfung der Optionen
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "2000")) == null, "pregen=2000 ok");
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "2000", "border", "true")) == null, "pregen + border ok");
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "50")) != null, "zu kleiner Radius abgelehnt");
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "zwei")) != null, "kein Zahl-Radius abgelehnt");
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "90000")) != null, "riesiger Radius abgelehnt");
    String e = validate(mgr, ServerType.PAPER, "1.21.4", Map.of("border", "true"));
    check(e != null && e.contains("pregen"), "border ohne pregen abgelehnt: " + e);
    check(validate(mgr, ServerType.PAPER, "1.21.4", Map.of("pregen", "2000", "border", "vielleicht")) != null, "border=vielleicht abgelehnt");
    check(validate(mgr, ServerType.CUSTOM, "LATEST", Map.of("jar", "https://x.de/a.jar", "jarkind", "direct", "pregen", "1000")) != null,
        "pregen bei Direktverbindung abgelehnt");

    // ------------------------------------------------------------ Chunky per Modrinth
    ManagedServer ps = new ManagedServer("p", ServerType.PAPER, "1.21.4", "2G", "F", 1);
    ps.options.put("pregen", "1000");
    check(!Json.write(mgr.containers().buildSpec(ps, "img", ps.options)).contains("chunky"), "Paper: Chunky nicht über MODRINTH_PROJECTS (lädt mcnet selbst)");
    ManagedServer fs = new ManagedServer("f", ServerType.FABRIC, "1.21.4", "2G", "F", 1);
    fs.options.put("pregen", "1000");
    String fjs = Json.write(mgr.containers().buildSpec(fs, "img", fs.options));
    check(fjs.contains("chunky?") && fjs.contains("fabricproxy-lite"), "Fabric: Chunky optional (chunky?) + Proxy-Mod");
    ManagedServer ns = new ManagedServer("n", ServerType.PAPER, "1.21.4", "2G", "F", 1);
    check(!Json.write(mgr.containers().buildSpec(ns, "img", ns.options)).contains("chunky"), "ohne pregen kein Chunky");

    // ------------------------------------------------------------ Chunky laden (Modrinth-Attrappe)
    List<String> downloads = new CopyOnWriteArrayList<>();
    mgr.pregen().modDownload = (slug, loaders, ver, dir) -> {
      downloads.add(slug + "|" + String.join("/", loaders) + "|" + ver);
      if (ver != null && ver.startsWith("26.4")) {
        throw new UserException(slug + " gibt es nicht für " + String.join("/", loaders) + " " + ver);
      }
      Files.createDirectories(dir);
      Files.writeString(dir.resolve("Chunky-Bukkit-1.4.40.jar"), "x");
      return "Chunky-Bukkit-1.4.40.jar";
    };
    // NeoForge 26.4: Chunky fehlt → Server ohne Vorgenerierung, kein Fehler
    Files.createDirectories(localServers.resolve("neo/mods"));
    Files.writeString(localServers.resolve("neo/mods/proxy-compatible-forge-1.0.jar"), "x"); // kein Download im Test
    mgr.create(new ServerManager.CreateRequest("neo", ServerType.NEOFORGE, "26.4", "2G", "Florian",
        Map.of("pregen", "1000")), m -> { }).get(60, TimeUnit.SECONDS);
    check(mgr.get("neo") != null && !mgr.pregen().pregenActive("neo") && !mgr.get("neo").options.containsKey("pregen"),
        "Mod-Server ohne passendes Chunky: wird ohne Vorgenerierung erstellt");
    downloads.clear();

    // ------------------------------------------------------------ Ablauf
    List<List<String>> sent = new CopyOnWriteArrayList<>();
    AtomicReference<String> progress = new AtomicReference<>("No tasks running.");
    mgr.access().rconHook = (s, cmds) -> {
      sent.add(cmds);
      return cmds.stream().map(c -> c.equals("chunky progress") ? progress.get() : "").toList();
    };
    mgr.create(new ServerManager.CreateRequest("welt", ServerType.PAPER, "26.4", "2G", "Florian",
        Map.of("pregen", "1000", "border", "true", "channel", "experimental")), m -> { }).get(60, TimeUnit.SECONDS);
    check(downloads.equals(List.of("chunky|paper/spigot/bukkit|26.4", "chunky|paper/spigot/bukkit|null"))
        && Files.exists(localServers.resolve("welt/plugins/Chunky-Bukkit-1.4.40.jar")),
        "Paper 26.4: Chunky noch nicht freigegeben → neueste Plugin-Version: " + downloads);
    check(!Json.write(docker.containers.get("mcnet-welt")).contains("MODRINTH_PROJECTS"), "kein MODRINTH_PROJECTS → Start scheitert nicht");
    NetworkState.Pregen job = st.pregen("welt");
    check(job != null && job.started() && job.radius() == 1000 && job.border(), "Auftrag gestartet: " + job);
    List<String> first = sent.isEmpty() ? List.of() : sent.get(0);
    check(first.contains("worldborder set 2000") && first.contains("worldborder center 0 0"), "Weltgrenze 2000 (Durchmesser)");
    check(first.contains("chunky radius 1000") && first.contains("chunky start") && first.contains("chunky center 0 0"),
        "Chunky mit Radius 1000 gestartet: " + first);
    check(mgr.pregen().pregenActive("welt") && events.stream().anyMatch(t -> t.contains("vorgeneriert")), "gesperrt + Meldung");

    // Spieler, der beitreten will, wartet
    Player flo = SelfTest10.player("Florian", UUID.randomUUID());
    mgr.routing().connectWhenReady(flo, "welt", CompletableFuture.completedFuture(mgr.get("welt").registered));
    Thread.sleep(200);
    List<String> box = SelfTest10.msgs.get("Florian");
    check(box.stream().anyMatch(m -> m.contains("generiert gerade die Welt vor")) && SelfTest10.connects.isEmpty(),
        "Beitritt gesperrt, Spieler wartet");

    // Fortschritt
    progress.set("§a[Chunky] Task running for world. Processed: 1234 chunks (25.50%), ETA: 0:03:10, Rate: 120.0 cps, Current: 3, 4");
    mgr.pregen().pregenTick();
    job = st.pregen("welt");
    check(job != null && job.percent() == 25.5 && "0:03:10".equals(job.eta()), "Fortschritt 25,5 %: " + job);
    String txt = mgr.pregen().pregenText("welt");
    check(txt.contains("25,5 %") && txt.contains("0:03:10"), "Text: " + txt);

    // Persistenz
    st.setPregen("welt", new NetworkState.Pregen(1000, true, true, 30, "0:02:00"));
    NetworkState reloaded = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    check(reloaded.pregen("welt") != null && reloaded.pregen("welt").radius() == 1000, "Auftrag übersteht Neustart des Proxys");

    // Chunky läuft nicht mehr, aber nicht fertig → neu anstoßen
    progress.set("No tasks running.");
    sent.clear();
    mgr.pregen().pregenTick();
    check(sent.stream().anyMatch(c -> c.contains("chunky start")) && sent.stream().noneMatch(c -> c.contains("worldborder set 2000")),
        "abgebrochene Aufgabe wird fortgesetzt (ohne Weltgrenze erneut zu setzen)");

    // fertig
    progress.set("[Chunky] Task finished for world. Processed: 15876 chunks (100.00%), Total time: 0:04:12");
    mgr.pregen().pregenTick();
    check(!mgr.pregen().pregenActive("welt") && st.pregen("welt") == null, "fertig → freigegeben");
    check(SelfTest10.connects.contains("Florian->welt"), "wartender Spieler wird verbunden: " + SelfTest10.connects);
    check(events.stream().anyMatch(t -> t.contains("Welt vorgeneriert")), "Fertig-Meldung");

    // Abbrechen
    st.setPregen("welt", new NetworkState.Pregen(500, false, true, 10, null));
    sent.clear();
    mgr.pregen().cancelPregen("welt").get(10, TimeUnit.SECONDS);
    check(!mgr.pregen().pregenActive("welt") && sent.stream().anyMatch(c -> c.contains("chunky cancel")), "Abbrechen");
    check(SelfTest10.err(() -> mgr.pregen().cancelPregen("welt")) != null, "Abbrechen ohne Auftrag → Fehler");

    // Klonen generiert nicht erneut
    mgr.stop("welt", "test").get(30, TimeUnit.SECONDS);
    mgr.cloneServer("welt", "welt2", "Florian", m -> { }).get(60, TimeUnit.SECONDS);
    check(!mgr.pregen().pregenActive("welt2") && !mgr.get("welt2").options.containsKey("pregen"), "Klon ohne Vorgenerierung");

    // Löschen räumt auf
    st.setPregen("welt2", new NetworkState.Pregen(500, false, false, 0, null));
    st.forgetServer("welt2");
    check(st.pregen("welt2") == null, "forgetServer entfernt Auftrag");

    // Audit
    String[] au = McCommand.auditEntry("pregen", new String[] {"pregen", "welt", "stop"});
    check(au != null && au[0].equals("pregen stop"), "Audit: pregen stop");

    // ------------------------------------------------------------ Client neuer als die Lobby
    check(mgr.routing().newerClientTarget(778, "26.4") == null, "Lobby-Version unbekannt → keine Umleitung");
    mgr.routing().lobbyProtocol = 777;
    mgr.routing().lobbyVersion = "26.3";
    ManagedServer w2 = mgr.get("welt2");
    w2.protocol = 778;
    check(mgr.routing().newerClientTarget(778, "26.4") == w2, "26.4-Client → Server mit Protokoll 778");
    check(mgr.routing().newerClientTarget(777, "26.3") == null, "gleiche Version wie die Lobby → Lobby");
    check(mgr.routing().newerClientTarget(779, "26.5") == null, "keine passende Version → keine Umleitung");
    w2.protocol = 0;
    w2.mcVersion = "26.4";
    check(mgr.routing().newerClientTarget(778, "26.4") == w2, "ohne Protokoll: über die Versionsnummer");
    st.setPregen("welt2", new NetworkState.Pregen(500, false, true, 1, null));
    check(mgr.routing().newerClientTarget(778, "26.4") == null, "gesperrter Server (Vorgenerierung) wird übersprungen");
    st.setPregen("welt2", null);

    // ------------------------------------------------------------ dynamischer Heap
    check(MinecraftVersions.initHeapMb(4096) == 1024 && MinecraftVersions.initHeapMb(1024) == 512 && MinecraftVersions.initHeapMb(400) == 400
        && MinecraftVersions.initHeapMb(16384) == 2048, "Start-Heap: 1/4, 512 MB … 2 GB");
    check(MinecraftVersions.startNeedMb(4096) == 2560 && MinecraftVersions.startNeedMb(1024) == 1024,
        "Budget beim Start: halbes Limit, mind. Start-Heap + 512 MB: " + MinecraftVersions.startNeedMb(4096) + "/" + MinecraftVersions.startNeedMb(1024));
    ManagedServer big = new ManagedServer("big", ServerType.PAPER, "1.21.4", "4G", "F", 1);
    String bjs = Json.write(mgr.containers().buildSpec(big, "img", big.options));
    check(bjs.contains("INIT_MEMORY=1024M") && bjs.contains("MAX_MEMORY=4096M") && !bjs.contains("\"MEMORY=")
        && bjs.contains("G1PeriodicGCInterval"), "dynamischer Heap: INIT/MAX_MEMORY + Rückgabe an das System");
    Settings fixed = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "x", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_DYNAMIC_HEAP", "false"));
    check(!fixed.dynamicHeap() && cfg.dynamicHeap(), "MCNET_DYNAMIC_HEAP=false schaltet ab, Standard an");
    ServerManager fm = new ServerManager(px, null, new SelfTest3.NullLogger(), fixed);
    String fjs2 = Json.write(fm.containers().buildSpec(big, "img", big.options));
    check(fjs2.contains("MEMORY=4G") && !fjs2.contains("INIT_MEMORY"), "fester Heap wie bisher");

    Map<String, Object> oldC = Map.of("Config", Map.of("Env", List.of("TYPE=PAPER", "MEMORY=4G")));
    Map<String, Object> newC = Map.of("Config", Map.of("Env", List.of("TYPE=PAPER", "INIT_MEMORY=1024M", "MAX_MEMORY=4096M")));
    check(mgr.containers().memoryModeOutdated(oldC) && !mgr.containers().memoryModeOutdated(newC) && !mgr.containers().memoryModeOutdated(Map.of()),
        "alter Container (MEMORY=) wird beim nächsten Start umgestellt");
    check(fm.containers().memoryModeOutdated(newC) && !fm.containers().memoryModeOutdated(oldC), "… und zurück bei MCNET_DYNAMIC_HEAP=false");

    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
    System.exit(fails);
  }
}
