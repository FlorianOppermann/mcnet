package de.oppermann.mcnet.monitor;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.moderation.ModerationTest;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerLifecycle;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.Web;
import de.oppermann.mcnet.web.WebAccounts;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** Leistungsüberwachung: Auslesen, Zeitreihen, Warnungen, Dashboard. */
class PerformanceMonitorTest {

  /** Antworten eines gespielten Servers. */
  static final class FakeServer {
    volatile double avgMs = 2.5;
    volatile int players = 1;
    volatile boolean hang;
    volatile boolean old; // vor 1.20.3: kein /tick query
    volatile boolean frozen;
    final List<List<String>> calls = new CopyOnWriteArrayList<>();

    String answer(String cmd) {
      return switch (cmd) {
        case "list" -> "There are " + players + " of a max of 20 players online: Tom";
        case "tick query" -> old ? "Unknown or incomplete command, see below for error\ntick query<--[HERE]"
            : frozen ? "The game is frozen\nTarget tick rate: 20.0 per second."
            : "The game is running normally\nTarget tick rate: 20.0 per second.\nAverage time per tick: "
                + String.format(Locale.ROOT, "%.1f", avgMs) + "ms (Target: 50.0ms)\nPercentiles: P50: "
                + String.format(Locale.ROOT, "%.1f", avgMs * 0.9) + "ms P95: " + String.format(Locale.ROOT, "%.1f", avgMs * 1.6)
                + "ms P99: 9.0ms, sample: 100";
        case "tps" -> "§6TPS from last 1m, 5m, 15m: §a" + String.format(Locale.ROOT, "%.1f", Math.min(20, 1000 / Math.max(50, avgMs)))
            + ", §a20.0, §a20.0";
        case "mspt" -> "§6Server tick times §e(§7avg§e/§7min§e/§7max§e)§6 from last 5s§7,§6 10s§7,§6 1m§e:\n§6◴ §a1.0§7/§a0.5§7/§a3.0§7, §a1.1§7/§a0.5§7/§a3.1§7, §a"
            + String.format(Locale.ROOT, "%.1f", avgMs) + "§7/§a0.4§7/§a12.0";
        case "paper chunkinfo *" -> "§9Chunks in §aworld§3:\n§9Total: §3400 §9Inactive: §30 §9Border: §310 §9Ticking: §320 §9Entity: §3370\n"
            + "§9Chunks in §aworld_nether§3:\n§9Total: §325 §9Inactive: §30 §9Border: §30 §9Ticking: §30 §9Entity: §325\n"
            + "§9Total: §3425 §9Inactive: §30 §9Border: §310 §9Ticking: §320 §9Entity: §3395";
        case "execute if entity @e" -> "Test passed, count: 312";
        case "neoforge tps" -> "Overall: Mean tick time: " + avgMs + " ms. Mean TPS: " + Math.min(20, 1000 / Math.max(50, avgMs));
        default -> "Unknown or incomplete command, see below for error";
      };
    }
  }

  @Test
  void collectsSeriesAndAlerts() throws Exception {
    // ============================================================ Auslesen
    String tq = "The game is running normally\nTarget tick rate: 20.0 per second.\nAverage time per tick: 12.4ms (Target: 50.0ms)\n"
        + "Percentiles: P50: 10.2ms P95: 31.0ms P99: 44.9ms, sample: 100";
    double[] q = MetricParsers.tickQuery(tq);
    assertTrue(q[0] == 20.0 && q[1] == 12.4 && q[2] == 10.2 && q[3] == 31.0, "tick query: " + Arrays.toString(q));
    assertTrue(MetricParsers.tickQuery("The game is frozen") == null && MetricParsers.tickQuery("The game is sprinting") == null, "eingefroren/Sprint: keine Aussage");
    assertTrue(MetricParsers.tickQuery("Average time per tick: 3,5ms")[1] == 3.5, "auch mit Komma");
    assertTrue(MetricParsers.players("There are 3 of a max of 20 players online: a, b, c") == 3
        && MetricParsers.players("There are 0 out of maximum 20 players online.") == 0, "Spieler aus /list (Vanilla und Paper)");
    assertTrue(MetricParsers.count("Test passed, count: 1234") == 1234 && MetricParsers.count("Test failed") == 0, "Entities aus execute if entity");
    assertTrue(MetricParsers.chunks(new FakeServer().answer("paper chunkinfo *")) == 425 && Double.isNaN(MetricParsers.chunks("nix")), "Chunks: Summe aller Welten");
    double[] mspt = MetricParsers.paperMspt(new FakeServer().answer("mspt"));
    assertTrue(mspt[0] == 2.5 && mspt[1] == 12.0, "Paper /mspt: letzte Minute " + Arrays.toString(mspt));
    assertTrue(MetricParsers.unknown("§cUnknown or incomplete command, see below for error") && MetricParsers.unknown("Unknown command. Type \"/help\" for help.")
        && !MetricParsers.unknown("There are 0 of a max"), "Unbekannte Befehle erkannt");
    long[] a = MetricParsers.cpuTicks("cpu  100 0 100 700 100 0 0 0 0 0");
    long[] b = MetricParsers.cpuTicks("cpu  200 0 200 1300 100 0 0 0 0 0");
    assertTrue(a[0] == 200 && a[1] == 1000 && Math.abs(MetricParsers.cpuPercent(a, b) - 25.0) < 0.01, "CPU aus /proc/stat: " + MetricParsers.cpuPercent(a, b));
    double[] hj = MetricParsers.parseHostJob("cpu  100 0 100 700 100 0 0 0 0 0\nMemTotal:       8000000 kB\nMemAvailable:   2000000 kB\ncpu  200 0 200 1300 100 0 0 0 0 0\n");
    assertTrue(Math.abs(hj[0] - 25) < 0.01 && Math.round(hj[1]) == 5859 && Math.round(hj[2]) == 7813, "Mess-Job auf dem Knoten: " + Arrays.toString(hj));

    // ============================================================ Zeitreihe
    MetricSeries s = new MetricSeries(2);
    long t0 = 1_800_000_000L - 1_800_000_000L % 600;
    for (int i = 0; i < 25; i++) {
      s.add(new double[] {t0 + i * 60, i, i == 3 ? Double.NaN : 10});
    }
    assertTrue(s.query(3600, t0 + 24 * 60).size() == 25, "Minutenwerte bis 24 h");
    List<double[]> co = s.query(7 * 86400, t0 + 24 * 60);
    assertTrue(co.size() == 3 && co.get(0)[0] == t0 && co.get(0)[1] == 4.5 && co.get(0)[2] == 10 && co.get(1)[1] == 14.5 && co.get(2)[1] == 22,
        "10-Minuten-Mittel (NaN zählt nicht, angefangener Block dabei): " + co.size());
    // 30 h später: Minutenwerte weg, Mittel bleiben
    s.add(new double[] {t0 + 30 * 3600, 1, 1});
    assertTrue(s.query(3600 * 24, t0 + 30 * 3600).size() == 1 && s.query(7 * 86400, t0 + 30 * 3600).size() == 4, "Minutenwerte nach 24 h verworfen, Mittel bleiben");
    s.add(new double[] {t0 + 8 * 86400, 2, 2});
    assertTrue(s.query(7 * 86400, t0 + 8 * 86400).size() == 2 && s.query(7 * 86400, t0 + 8 * 86400).get(0)[0] >= t0 + 86400,
        "Nach 7 Tagen alles Alte verworfen");
    MetricSeries s2 = new MetricSeries(2);
    s2.load(s.toJson(), t0 + 8 * 86400);
    assertTrue(s2.query(3600, t0 + 8 * 86400).size() == 1 && s2.last()[1] == 2, "Speichern/Laden");
    assertTrue(MonitorViews.row(new double[] {5, Double.NaN, 1.234}).toString().equals("[5, null, 1.2]"), "JSON-Zeile: NaN → null, gerundet");

    // ============================================================ Netzwerk
    Path servers = Files.createTempDirectory("srv");
    FakeDocker local = new FakeDocker(servers);
    Path nodeServers = Files.createTempDirectory("node");
    FakeDocker node = new FakeDocker(nodeServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px = (ProxyServer) Proxy.newProxyInstance(PerformanceMonitorTest.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
        (o, m, args2) -> switch (m.getName()) {
          case "getPlayer" -> Optional.empty();
          case "getAllPlayers" -> List.of();
          case "getServer" -> Optional.empty();
          case "registerServer" -> ModerationTest.rs((com.velocitypowered.api.proxy.server.ServerInfo) args2[0]);
          default -> null; });
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", servers.toString(), "MCNET_DOCKER_URL", local.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "5", "MCNET_MAX_RAM", "12G"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    Files.writeString(data.resolve("nodes.properties"), "homelab.docker=" + node.url() + "\nhomelab.address=100.64.1.2\nhomelab.dir=/opt/mcnet-node/servers\nhomelab.maxram=5G\nhomelab.ports=25600-25609\n");
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();
    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    mgr.creator().create(new ServerManager.CreateRequest("alt", ServerType.FABRIC, "1.20.1", "2G", "Florian", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    mgr.creator().create(new ServerManager.CreateRequest("aus", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    // NeoForge auf dem Knoten direkt eintragen (Anlegen würde den Proxy-Mod herunterladen)
    ManagedServer moddedSrv = new ManagedServer("modded", ServerType.NEOFORGE, "1.21.1", "4G", "Florian", 1);
    moddedSrv.node = "homelab";
    java.lang.reflect.Field sf = ServerManager.class.getDeclaredField("servers"); sf.setAccessible(true);
    @SuppressWarnings("unchecked") Map<String, ManagedServer> smap = (Map<String, ManagedServer>) sf.get(mgr);
    smap.put("modded", moddedSrv);
    ManagedServer survival = mgr.get("survival");
    ManagedServer modded = mgr.get("modded");
    ManagedServer alt = mgr.get("alt");
    for (ManagedServer x : List.of(survival, modded, alt)) {
      x.running = true;
    }
    mgr.get("aus").running = false;
    survival.usage = new DockerClient.Usage(1500, 2560, 85.0);
    modded.usage = new DockerClient.Usage(3000, 5120, 160.0);

    Map<String, FakeServer> fake = new ConcurrentHashMap<>();
    fake.put("survival", new FakeServer());
    fake.put("modded", new FakeServer());
    FakeServer oldFabric = new FakeServer();
    oldFabric.old = true;
    fake.put("alt", oldFabric);
    AtomicLong clock = new AtomicLong(t0);
    List<String> discord = new CopyOnWriteArrayList<>();
    PerformanceMonitor mon = new PerformanceMonitor(mgr, data.resolve("perf"), TestSupport.LOG);
    mon.setClock(clock::get);
    mon.setDiscord((text, logs) -> discord.add(text + (logs == null ? "" : " | " + logs)));
    mon.setRcon((srv, cmds) -> {
      FakeServer f = fake.get(srv.name);
      if (f == null || f.hang) throw new IOException("Read timed out");
      f.calls.add(List.copyOf(cmds));
      List<String> out = new ArrayList<>();
      for (String c : cmds) out.add(f.answer(c));
      return out;
    });
    Map<String, double[]> hostValues = new ConcurrentHashMap<>();
    hostValues.put("local", new double[] {30, 4000, 7800, 55});
    hostValues.put("homelab", new double[] {10, 2000, 16000, 40});
    mon.setHostProbe((n, minute) -> hostValues.get(n.name));
    mgr.setMonitor(mon);

    Runnable minute = () -> { mon.tick(); clock.addAndGet(60); };
    minute.run();
    MetricSeries ss = mon.series(PerformanceMonitor.serverKey("survival"));
    double[] r = ss.last();
    assertTrue(r != null && r[1] == 20.0 && r[2] == 2.5 && r[3] == 4.0 && r[4] == 85.0 && r[5] == 1500 && r[6] == 2560 && r[7] == 1
        && r[8] == 425 && r[9] == 312, "Paper: TPS, Tick-Zeit, P95, CPU, RAM, Spieler, Chunks, Entities: " + Arrays.toString(r));
    assertTrue(survival.tps == 20.0, "TPS für die Lobby-Anzeige gesetzt");
    double[] rm = mon.series(PerformanceMonitor.serverKey("modded")).last();
    assertTrue(rm[1] == 20.0 && rm[2] == 2.5 && Double.isNaN(rm[8]) && rm[9] == 312 && rm[5] == 3000, "NeoForge (Knoten): ohne Chunks: " + Arrays.toString(rm));
    double[] ra = mon.series(PerformanceMonitor.serverKey("alt")).last();
    assertTrue(Double.isNaN(ra[1]) && Double.isNaN(ra[2]) && ra[7] == 1 && ra[9] == 312, "Fabric vor 1.20.3: Spieler und Entities, keine Tick-Werte: " + Arrays.toString(ra));
    minute.run();
    assertTrue(!oldFabric.calls.get(1).contains("tick query"), "Nicht unterstützter Befehl wird danach weggelassen: " + oldFabric.calls.get(1));
    assertTrue(mon.series(PerformanceMonitor.serverKey("aus")) == null, "Gestoppter Server wird nicht gemessen");
    assertTrue(mon.series(PerformanceMonitor.nodeKey("local")).last()[1] == 30 && mon.series(PerformanceMonitor.nodeKey("homelab")).last()[4] == 40, "Knoten gemessen");
    assertTrue(discord.isEmpty() && mon.alerts().activeAlerts().isEmpty(), "Alles normal: keine Warnung");

    // ============================================================ Lag
    fake.get("survival").avgMs = 80; // 12,5 TPS
    minute.run();
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty(), "Lag erst nach 3 Minuten");
    minute.run();
    assertTrue(mon.alerts().activeAlerts().size() == 1 && discord.size() == 1 && discord.get(0).contains("survival") && discord.get(0).contains("laggt")
        && discord.get(0).contains("TPS 12,5") && discord.get(0).contains("80 ms"), "Lag-Warnung: " + discord);
    minute.run();
    assertTrue(discord.size() == 1, "… nur einmal gemeldet");
    fake.get("survival").avgMs = 45; // 20 TPS laut Paper (Ziel 50 ms)
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty() && discord.size() == 2 && discord.get(1).contains("wieder flüssig"), "Entwarnung: " + discord);
    assertTrue(mon.alerts().history(5).get(0).kind() == AlertKind.LAG && mon.alerts().history(5).get(0).ended() > 0, "Im Verlauf");

    // ============================================================ RAM
    survival.usage = new DockerClient.Usage(2500, 2560, 90.0);
    minute.run(); minute.run(); minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.kind() == AlertKind.RAM && x.subject().equals("survival")) && discord.get(discord.size() - 1).contains("RAM"),
        "RAM-Warnung pro Server: " + discord.get(discord.size() - 1));
    survival.usage = new DockerClient.Usage(1500, 2560, 90.0);
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty(), "RAM-Entwarnung");
    hostValues.put("local", new double[] {30, 7600, 7800, 55});
    minute.run(); minute.run(); minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.subject().equals("host:local")) && discord.get(discord.size() - 1).contains("Hetzner"),
        "RAM-Warnung für den Knoten: " + discord.get(discord.size() - 1));
    hostValues.put("local", new double[] {30, 4000, 7800, 93});
    minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.kind() == AlertKind.DISK) && discord.get(discord.size() - 1).contains("93 %"), "Platten-Warnung");
    hostValues.put("local", new double[] {30, 4000, 7800, 60});
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty(), "Knoten wieder ok");

    // ============================================================ Discord pro Art
    int before = discord.size();
    String summary = mon.setConfig(Map.of("discord", Map.of("lag", false), "lagTps", 18.0, "lagMinutes", 1));
    assertTrue(summary.contains("lag=aus") && summary.contains("Lag <18,0"), "Einstellungen: " + summary);
    fake.get("survival").avgMs = 60; // 16,7 TPS
    minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.kind() == AlertKind.LAG) && discord.size() == before, "Lag ohne Discord: nur im Dashboard");
    fake.get("survival").avgMs = 3;
    minute.run();
    assertTrue(discord.size() == before && mon.alerts().activeAlerts().isEmpty(), "… auch die Entwarnung bleibt still");
    PerformanceMonitor reloaded = new PerformanceMonitor(mgr, data.resolve("perf"), TestSupport.LOG);
    assertTrue(!reloaded.config.discord(AlertKind.LAG) && reloaded.config.lagTps == 18.0 && reloaded.alerts().history(50).size() == mon.alerts().history(50).size(),
        "Einstellungen und Verlauf bleiben nach Neustart");
    mon.setConfig(Map.of("lagTps", 99, "ramPercent", 10));
    assertTrue(mon.config.lagTps == 19.5 && mon.config.ramPercent == 50, "Grenzwerte werden begrenzt");
    mon.setConfig(Map.of("discord", Map.of("lag", true), "lagTps", 15, "lagMinutes", 3, "ramPercent", 95));

    // ============================================================ Hängt / Absturz
    fake.get("modded").hang = true;
    minute.run(); minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty(), "Hängen erst nach 3 Minuten ohne Antwort");
    minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.kind() == AlertKind.CRASH && x.subject().equals("modded"))
        && discord.get(discord.size() - 1).contains("reagiert nicht mehr"), "Hängt-Warnung: " + discord.get(discord.size() - 1));
    fake.get("modded").hang = false;
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty() && discord.get(discord.size() - 1).contains("reagiert wieder"), "… und Entwarnung");
    // Absturz kommt vom ServerManager als Ereignis
    mon.alerts().event(AlertKind.CRASH, "modded", "⚠️ **modded** hat sich unerwartet beendet (Exited (137))", "java.lang.OutOfMemoryError");
    assertTrue(discord.get(discord.size() - 1).contains("unerwartet beendet") && discord.get(discord.size() - 1).contains("OutOfMemoryError")
        && mon.alerts().history(1).get(0).text().contains("unerwartet"), "Absturz: Discord mit Log + Verlauf");
    mon.setConfig(Map.of("discord", Map.of("crash", false)));
    int b2 = discord.size();
    mon.alerts().event(AlertKind.CRASH, "modded", "💥 **modded** ist beim Start abgestürzt", null);
    assertTrue(discord.size() == b2 && mon.alerts().history(1).get(0).text().contains("beim Start"), "Absturz ohne Discord: nur Verlauf");
    mon.setConfig(Map.of("discord", Map.of("crash", true)));
    // frisch gestarteter Server, der noch nie geantwortet hat, gilt nicht als hängend
    FakeServer fresh = new FakeServer();
    fresh.hang = true;
    fake.put("alt", fresh);
    alt.running = false;
    minute.run();
    alt.running = true;
    for (int i = 0; i < 5; i++) minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().noneMatch(x -> x.subject().equals("alt")), "Startender Server (noch nie geantwortet) hängt nicht");
    fresh.hang = false;
    minute.run();
    assertTrue(!fresh.calls.isEmpty() && fresh.calls.get(fresh.calls.size() - 1).contains("tick query"), "Nach Neustart werden alle Befehle wieder probiert");
    // Server stoppt, während eine Warnung läuft → still aufgehoben
    fake.get("survival").avgMs = 90;
    minute.run(); minute.run(); minute.run();
    assertTrue(mon.alerts().activeAlerts().stream().anyMatch(x -> x.subject().equals("survival")), "Lag aktiv");
    int b3 = discord.size();
    survival.running = false;
    minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty() && discord.size() == b3 && survival.tps == null, "Server gestoppt: Warnung still erledigt");
    survival.running = true;
    fake.get("survival").avgMs = 3;
    minute.run();

    // Eingefrorener Server (/tick freeze): keine Lag-Warnung
    fake.get("survival").frozen = true;
    for (int i = 0; i < 4; i++) minute.run();
    assertTrue(mon.alerts().activeAlerts().isEmpty(), "/tick freeze: keine Lag-Warnung");
    assertTrue(MetricParsers.tickQuery(fake.get("survival").answer("tick query")) == null, "… tick query liefert dann nichts");
    fake.get("survival").frozen = false;

    // ============================================================ Dashboard-Daten
    Map<String, Object> ov = mon.views().overview();
    List<Object> srv = Json.arr(ov.get("servers"));
    Map<String, Object> sv = Json.obj(srv.stream().filter(x -> "survival".equals(Json.obj(x).get("name"))).findFirst().orElseThrow());
    Map<String, Object> now = Json.obj(sv.get("now"));
    assertTrue(now.get("tps") instanceof Number && Json.arr(now.get("spark")).size() >= 20 && "running".equals(sv.get("status")), "Übersicht mit aktuellen Werten und Verlauf: " + sv);
    Map<String, Object> aus = Json.obj(srv.stream().filter(x -> "aus".equals(Json.obj(x).get("name"))).findFirst().orElseThrow());
    assertTrue("sleeping".equals(aus.get("status")) && !Json.obj(aus.get("now")).containsKey("tps"), "Schlafender Server ohne Werte");
    assertTrue(Json.arr(ov.get("hosts")).size() == 2 && Json.arr(ov.get("kinds")).size() == 4 && !Json.arr(ov.get("recent")).isEmpty(), "Knoten, Arten, Verlauf");
    Map<String, Object> se = mon.views().seriesJson("server", "survival", "1h");
    assertTrue(Json.arr(se.get("rows")).size() >= 30 && ((Number) se.get("step")).intValue() == 60 && Json.arr(se.get("fields")).size() == 9
        && ((Number) se.get("ramLimit")).intValue() == 2560, "Zeitreihe 1 h");
    Map<String, Object> se7 = mon.views().seriesJson("server", "survival", "7d");
    assertTrue(((Number) se7.get("step")).intValue() == 600 && !Json.arr(se7.get("rows")).isEmpty(), "Zeitreihe 7 Tage (10-Minuten-Mittel)");
    assertTrue(!Json.arr(mon.views().seriesJson("node", "homelab", "24h").get("rows")).isEmpty(), "Knoten-Zeitreihe");
    boolean threw = false;
    try { mon.views().seriesJson("server", "../etc", "1h"); } catch (UserException e) { threw = true; }
    assertTrue(threw, "Unbekannter Server → Fehler");
    // JSON muss gültig sein (keine NaN)
    String js = Json.write(ov) + Json.write(se7);
    assertTrue(!js.contains("NaN") && !js.contains("Infinity"), "Kein NaN im JSON");

    // Speichern, Laden, Aufräumen
    mon.save();
    assertTrue(Files.exists(data.resolve("perf/server-survival.json")) && Files.exists(data.resolve("perf/node-local.json")), "Dateien geschrieben");
    PerformanceMonitor m2 = new PerformanceMonitor(mgr, data.resolve("perf"), TestSupport.LOG);
    m2.setClock(clock::get);
    assertTrue(m2.series(PerformanceMonitor.serverKey("survival")).query(3600, clock.get()).size()
        == mon.series(PerformanceMonitor.serverKey("survival")).query(3600, clock.get()).size(), "Nach Neustart gleiche Daten");
    mgr.lifecycle().delete("aus").get(30, TimeUnit.SECONDS);
    Files.writeString(data.resolve("perf/server-weg.json"), "{\"fine\":[],\"coarse\":[]}");
    PerformanceMonitor m3 = new PerformanceMonitor(mgr, data.resolve("perf"), TestSupport.LOG);
    m3.cleanup();
    assertTrue(!Files.exists(data.resolve("perf/server-weg.json")) && Files.exists(data.resolve("perf/server-survival.json")), "Daten gelöschter Server werden entfernt");

    // Absturz-Ereignisse laufen jetzt über die Überwachung
    assertTrue(PerformanceMonitor.plan(survival, Set.of()).equals(List.of("list", "tick query", "tps", "mspt", "paper chunkinfo *", "execute if entity @e"))
        && PerformanceMonitor.plan(modded, Set.of("tick query")).equals(List.of("list", "neoforge tps", "execute if entity @e")), "Befehlsliste je Server-Typ");

    // Block aus "mcnet node add" (Kopplungscode) muss sich so einlesen lassen
    Properties np = new Properties();
    np.load(new java.io.StringReader("# mcnet node homelab\nhomelab.docker=http://100.64.1.5:2375\nhomelab.address=100.64.1.5\n"
        + "homelab.dir=/opt/mcnet-node/servers\nhomelab.maxram=6G\nhomelab.ports=25600-25699\nhomelab.proxmox=https://192.168.1.10:8006\n"
        + "homelab.proxmox.token=root@pam!mcnet-homelab=11111111-2222-3333-4444-555555555555\nhomelab.proxmox.node=pve\n"
        + "homelab.proxmox.vmid=113\nhomelab.proxmox.type=lxc\nhomelab.proxmox.fingerprint=" + "AB:".repeat(31) + "AB\nhomelab.proxmox.idle=15\n"));
    NodeRegistry.Node pn = NodeRegistry.parse("homelab", np);
    assertTrue(pn.maxRamMb == 6144 && pn.proxmox != null && pn.portFrom == 25600 && pn.powerIdleMinutes == 15, "Kopplungscode-Block wird als Knoten mit Proxmox erkannt");

    // Echte Minecraft-Version bei LATEST
    assertTrue("1.21.4".equals(ServerLifecycle.parseMcVersion("Paper 1.21.4")) && "26.3".equals(ServerLifecycle.parseMcVersion("26.3"))
        && "1.21.1".equals(ServerLifecycle.parseMcVersion("1.21.1")) && "26.4-snapshot-2".equals(ServerLifecycle.parseMcVersion("26.4-snapshot-2"))
        && ServerLifecycle.parseMcVersion("Velocity") == null && ServerLifecycle.parseMcVersion(null) == null, "Version aus dem Ping-Namen");
    ManagedServer lv = new ManagedServer("lv", ServerType.PAPER, "LATEST", "2G", "o", 1);
    assertTrue(lv.versionLabel().equals("latest"), "LATEST ohne Ping: " + lv.versionLabel());
    lv.mcVersion = "26.3";
    ManagedServer fixed = new ManagedServer("fx", ServerType.PAPER, "1.21.4", "2G", "o", 1);
    fixed.mcVersion = "1.21.4";
    assertTrue(lv.versionLabel().equals("latest (26.3)") && fixed.versionLabel().equals("1.21.4"), "Anzeige: " + lv.versionLabel());
    st.setMcVersion("survival", "1.21.4");
    assertTrue("1.21.4".equals(NetworkState.load(data.resolve("state.json"), TestSupport.LOG).mcVersion("survival")), "Version wird gespeichert");
    com.velocitypowered.api.command.CommandSource console = (com.velocitypowered.api.command.CommandSource) Proxy.newProxyInstance(
        PerformanceMonitorTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.command.CommandSource.class},
        (o, m, xa) -> switch (m.getName()) { case "hasPermission" -> true; case "hashCode" -> 1; case "equals" -> o == xa[0]; default -> null; });
    assertTrue(Json.write(new LobbyBridge(mgr, new McCommand(px, mgr, st, cfg), st, TestSupport.LOG)
        .handle(console, "servers", Map.of())).contains("versionLabel"), "Server-Liste enthält versionLabel");

    // Einrichtungs-Assistent
    Path plugDir = Files.createTempDirectory("plugins");
    SetupAssistant su = new SetupAssistant(mgr, st, () -> "", () -> false, plugDir);
    assertTrue(su.done("server") && !su.done("rules") && su.doneCount() == 1 && su.show(), "Erster Server zählt automatisch: " + su.doneCount());
    su.apply("done", "rules");
    su.apply("skip", "lobby");
    assertTrue(su.doneCount() == 3 && su.show(), "Schritte abhaken");
    boolean bad = false;
    try { su.apply("done", "quatsch"); } catch (UserException e) { bad = true; }
    assertTrue(bad, "Unbekannter Schritt abgelehnt");
    NetworkState st2 = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    assertTrue(st2.setupDone().containsAll(List.of("rules", "lobby")) && !st2.setupDismissed(), "Fortschritt wird gespeichert");
    Map<String, Object> sst = su.status();
    assertTrue(Json.arr(sst.get("steps")).size() == 4 && ((Number) sst.get("done")).intValue() == 3
        && !(Boolean) Json.obj(Json.obj(sst.get("extras")).get("bedrock")).get("ok")
        && Json.obj(sst.get("rules")).containsKey("maxram"), "Status für Lobby und Dashboard");
    Files.writeString(plugDir.resolve("Geyser-Velocity.jar"), "x");
    assertTrue(su.bedrock(), "Bedrock erkannt, wenn Geyser neben mcnet liegt");
    su.apply("dismiss", null);
    assertTrue(!su.show() && st.setupDismissed(), "Ausblenden");
    su.apply("show", null);
    su.apply("done", "extras");
    assertTrue(!su.show() && su.doneCount() == 4, "Alles erledigt → kein Hinweis mehr");
    su.apply("undo", "extras");
    assertTrue(su.show(), "Wieder öffnen");
    su.apply("reset", null);
    assertTrue(st.setupDone().isEmpty() && su.doneCount() == 1, "Von vorn");
    LobbyBridge sb = new LobbyBridge(mgr, new McCommand(px, mgr, st, cfg), st, TestSupport.LOG);
    sb.setSetup(su);
    com.velocitypowered.api.command.CommandSource adminSrc = (com.velocitypowered.api.command.CommandSource) Proxy.newProxyInstance(
        PerformanceMonitorTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.command.CommandSource.class},
        (o, m, xa) -> switch (m.getName()) { case "hasPermission" -> true; case "hashCode" -> 2; case "equals" -> o == xa[0]; default -> null; });
    Map<String, Object> viaBridge = Json.obj(sb.handle(adminSrc, "setup", Map.of("op", "done", "step", "lobby")));
    assertTrue(((Number) viaBridge.get("done")).intValue() == 2 && st.setupDone().contains("lobby"), "Über die Bridge (Lobby/Dashboard) abhaken");
    assertTrue("2/4".equals(Json.obj(sb.handle(adminSrc, "meta", Map.of())).get("setup")), "meta meldet offenen Assistenten an Admins");
    assertTrue(McCommand.auditEntry("setup", new String[] {"setup", "reset"})[0].equals("setup reset")
        && McCommand.auditEntry("setup", new String[] {"setup"}) == null, "Protokoll für /mc setup reset");
    su.apply("reset", null);

    // nodes.properties von außen geändert (mcnet node add) → wird von selbst neu geladen
    assertTrue(!mgr.reloadNodesIfChanged(), "nodes.properties unverändert: nichts tun");
    Files.writeString(data.resolve("nodes.properties"), Files.readString(data.resolve("nodes.properties"))
        + "zweit.docker=http://127.0.0.1:1\nzweit.address=127.0.0.1\nzweit.maxram=4G\n");
    Files.setLastModifiedTime(data.resolve("nodes.properties"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
    assertTrue(mgr.reloadNodesIfChanged() && mgr.nodes().get("zweit") != null && !mgr.reloadNodesIfChanged(), "Geänderte nodes.properties automatisch übernommen");

    // ============================================================ Web
    McCommand mc = new McCommand(px, mgr, st, cfg);
    LobbyBridge bridge = new LobbyBridge(mgr, mc, st, TestSupport.LOG);
    WebAccounts wacc = new WebAccounts(data.resolve("web.json"));
    AuditLog audit = new AuditLog(data.resolve("audit.log"), TestSupport.LOG, 90);
    ModerationService tools = new ModerationService(px, mgr, st, mc, new ModerationStore(data.resolve("mod.json"), TestSupport.LOG), audit);
    int port;
    try (java.net.ServerSocket s0 = new java.net.ServerSocket(0)) { port = s0.getLocalPort(); }
    Web web = new Web(port, wacc, mgr, mc, bridge, TestSupport.LOG);
    web.setTools(tools);
    web.setMonitor(mon);
    web.start();
    HttpClient hc = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    String base = "http://127.0.0.1:" + port;
    assertTrue(hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf")).build(), HttpResponse.BodyHandlers.ofString()).statusCode() == 401, "Ohne Anmeldung 401");
    String code = wacc.createCode("Florian");
    HttpResponse<String> reg = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/register")).header("X-Mcnet", "1")
        .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + code + "\",\"password\":\"geheimespw\"}")).build(), HttpResponse.BodyHandlers.ofString());
    String cookie = reg.headers().firstValue("set-cookie").orElse("").split(";")[0];
    HttpResponse<String> pr = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(pr.statusCode() == 200 && pr.body().contains("\"servers\"") && pr.body().contains("\"survival\"") && pr.body().contains("\"lagTps\""), "/api/perf");
    HttpResponse<String> ps = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf/series?kind=server&name=survival&range=6h")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(ps.statusCode() == 200 && ps.body().contains("\"rows\"") && ps.body().contains("\"config\""), "/api/perf/series");
    HttpResponse<String> pb = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf/series?kind=server&name=nix&range=6h")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(pb.statusCode() == 400, "Unbekannter Server → 400 (" + pb.statusCode() + ")");
    HttpResponse<String> pc = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf/config")).header("Cookie", cookie).header("X-Mcnet", "1")
        .POST(HttpRequest.BodyPublishers.ofString("{\"discord\":{\"ram\":false},\"diskPercent\":85}")).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(pc.statusCode() == 200 && !mon.config.discord(AlertKind.RAM) && mon.config.diskPercent == 85, "Einstellungen über das Dashboard");
    assertTrue(audit.query("perf", null, 0, 5).size() == 1 && audit.query("perf", null, 0, 5).get(0).detail().contains("ram=aus"), "… im Protokoll");
    HttpResponse<String> pg = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/perf/config")).header("Cookie", cookie).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(pg.statusCode() == 405, "Einstellungen nur per POST");
    HttpResponse<String> appjs = hc.send(HttpRequest.newBuilder(URI.create(base + "/app.js")).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(appjs.body().contains("function pagePerf") && appjs.body().contains("#/perf"), "Dashboard-Seite Leistung ausgeliefert");
    web.stop();
    mon.stop();
  }
}
