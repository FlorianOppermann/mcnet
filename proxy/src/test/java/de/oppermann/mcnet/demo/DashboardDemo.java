package de.oppermann.mcnet.demo;

import com.sun.net.httpserver.HttpServer;
import de.oppermann.mcnet.SelfTest17;
import de.oppermann.mcnet.SelfTest18;
import de.oppermann.mcnet.SelfTest19;
import de.oppermann.mcnet.SelfTest3;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.server.UpdateChecker;
import de.oppermann.mcnet.server.UpdateService;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.web.Web;
import de.oppermann.mcnet.web.WebAccounts;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;

/** Startet das Dashboard mit Beispieldaten (ohne Docker) für Browser-Tests. */
public class DashboardDemo {
  public static void main(String[] a) throws Exception {
    HttpServer fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    fake.createContext("/", ex -> {
      String p = ex.getRequestURI().getPath();
      byte[] b = p.equals("/containers/json") ? "[]".getBytes()
          : p.endsWith("/logs") ? "[12:00:01 INFO]: Starting minecraft server version 1.21.4\n[12:00:09 INFO]: Done (8.1s)! For help, type \"help\"\n\u001b[32m[12:01:00 INFO]: PixHD joined the game\u001b[0m\n".getBytes()
          : "{\"message\":\"no\"}".getBytes();
      ex.sendResponseHeaders(p.equals("/containers/json") || p.endsWith("/logs") ? 200 : 404, b.length); ex.getResponseBody().write(b); ex.close();
    });
    fake.start();
    String url = "http://127.0.0.1:" + fake.getAddress().getPort();
    Path root = Files.createTempDirectory("demo");
    Path servers = Files.createDirectories(root.resolve("servers"));
    Files.createDirectories(servers.resolve("survival/plugins"));
    Files.writeString(servers.resolve("survival/server.properties"), "motd=Survival\npvp=true\n");
    Files.writeString(servers.resolve("survival/plugins/worldedit.jar"), "x");
    Files.createDirectories(servers.resolve("survival/world"));
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "x", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", servers.toString(), "MCNET_DOCKER_URL", url, "MCNET_ADMINS", "PixHD", "MCNET_MAX_RAM", "8G"));
    com.velocitypowered.api.proxy.ProxyServer px = (com.velocitypowered.api.proxy.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
        DashboardDemo.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ProxyServer.class},
        (o, mm, args) -> switch (mm.getName()) { case "getServer", "getPlayer" -> Optional.empty(); case "getAllPlayers" -> List.of(); default -> null; });
    ServerManager mgr = new ServerManager(px, null, new SelfTest3.NullLogger(), cfg);
    Files.writeString(root.resolve("nodes.properties"), "homelab.docker=http://127.0.0.1:1\nhomelab.address=100.64.0.7\nhomelab.maxram=8G\nhomelab.proxmox=https://192.168.1.10:8006\nhomelab.proxmox.token=root@pam!mcnet=11111111-2222-3333-4444-555555555555\nhomelab.proxmox.vmid=113\nhomelab.proxmox.fingerprint=" + "AB:".repeat(31) + "AB\n");
    mgr.loadNodes(root.resolve("nodes.properties"));
    mgr.nodes().get("homelab").online = false;
    mgr.nodes().get("homelab").poweredOff = true;
    mgr.nodes().local().diskPercent = 42;
    java.lang.reflect.Field f = ServerManager.class.getDeclaredField("servers"); f.setAccessible(true);
    @SuppressWarnings("unchecked") Map<String, ManagedServer> m = (Map<String, ManagedServer>) f.get(mgr);
    ManagedServer s1 = new ManagedServer("survival", ServerType.PAPER, "1.21.4", "3G", "PixHD", 1); s1.running = true;
    s1.usage = new DockerClient.Usage(2100, 3400, 37.4);
    s1.tps = 13.4;
    ManagedServer s2 = new ManagedServer("delight", ServerType.MODPACK, "1.21.1", "6G", "PixHD", 1); s2.pack = "curseforge:delightful-engineering-2"; s2.loader = "neoforge";
    ManagedServer s3 = new ManagedServer("atm10", ServerType.MODPACK, "1.21.1", "8G", "PixHD", 1); s3.node = "homelab"; s3.port = 25600; s3.rconPort = 25601; s3.pack = "curseforge:all-the-mods-10"; s3.loader = "neoforge";
    ManagedServer s4 = new ManagedServer("vanilla", ServerType.FABRIC, "LATEST", "2G", "Tom", 1);
    m.put("survival", s1); m.put("delight", s2); m.put("atm10", s3); m.put("vanilla", s4);
    ManagedServer s5 = new ManagedServer("snapshot", ServerType.CUSTOM, "26.4", "3G", "PixHD", 1); s5.running = true;
    s5.options.put("jar", "upload"); s5.options.put("jarkind", "direct"); s5.options.put("jarsoftware", "Vanilla"); s5.options.put("publicport", "25600");
    ManagedServer s6 = new ManagedServer("neu", ServerType.PAPER, "26.4", "3G", "PixHD", 1); s6.options.put("channel", "experimental");
    m.put("snapshot", s5); m.put("neu", s6);
    NetworkState st = NetworkState.load(root.resolve("state.json"), new SelfTest3.NullLogger());
    mgr.setNetworkState(st);
    BackupService bk = new BackupService(mgr, st, new SelfTest3.NullLogger(), "Europe/Berlin");
    bk.jobs = (n, script, args) -> "1234\n";
    java.nio.file.Path bkd = servers.resolve(".backups/survival");
    Files.createDirectories(bkd);
    Files.write(bkd.resolve("20261213-043000-auto.tar.gz"), new byte[1_800_000]);
    Files.write(bkd.resolve("20261212-043000-auto.tar.gz"), new byte[1_700_000]);
    Files.write(bkd.resolve("20261211-191502-manual.tar.gz"), new byte[1_650_000]);
    mgr.setBackups(bk);
    PluginPacks packs = new PluginPacks(root, new SelfTest3.NullLogger());
    packs.source = new SelfTest17.Fake();
    packs.saveCustom("Survival Basis", "Voice-Chat und Sitzen", java.util.List.of("simple-voice-chat", "gsit"), null);
    mgr.setPacks(packs);
    st.setServerPacks("survival", java.util.Set.of("komfort"));
    st.setPackFiles("survival", java.util.Map.of("essentialsx", "essentialsx-1.0.jar", "luckperms", "luckperms-1.0.jar"));
    s4.mcVersion = "1.21.4";
    Files.createDirectories(servers.resolve("vanilla"));
    Files.writeString(servers.resolve("vanilla/fabric-server-mc.1.21.4-loader.0.16.10-launcher.1.0.1.jar"), "x");
    ModpackCreator mpk = new ModpackCreator(mgr, root, new SelfTest3.NullLogger());
    mpk.api = new SelfTest18.Fake();
    mpk.publicBase = () -> "http://flo.duckdns.org:8100/";
    mgr.setModpacks(mpk);
    mpk.add("vanilla", "sodium", "mod"); mpk.add("vanilla", "lithium", "mod"); mpk.add("vanilla", "ledger", "mod");
    mpk.add("vanilla", "fresh-animations", "resourcepack");
    mpk.putConfig("vanilla", "config/sodium-options.json", new java.io.ByteArrayInputStream("{}".getBytes()), 4096);
    mpk.apply("vanilla", x -> { });
    mpk.setMeta("vanilla", "Tom's Pack", null);
    st.setBackupSchedule("04:30");
    st.setBackupLastRun(System.currentTimeMillis() - 3 * 3600_000L);
    st.setPregen("neu", new NetworkState.Pregen(2000, true, true, 42.3, "0:07:15"));
    st.setAlwaysOn("survival", true); st.whitelistAdd("Freund1"); st.setAddress("flo.duckdns.org:25566");
    McCommand mc = new McCommand(px, mgr, st, cfg);
    mgr.setTemplates(new Templates(root));
    mgr.templates().save(new Templates.Template("survival-basis", "paper", "1.21.4", "3G", Map.of("difficulty", "hard"), true, false, "survival", 1));
    LobbyBridge bridge = new LobbyBridge(mgr, mc, st, new SelfTest3.NullLogger());
    PlaytimeStats stats = new PlaytimeStats(root.resolve("stats.json"), new SelfTest3.NullLogger(), "Europe/Berlin");
    long now = System.currentTimeMillis();
    String[] names = {"PixHD", "Freund1", "Tom", "Ben", "Lena"};
    String[] srvs = {"survival", "delight", "vanilla", "lobby"};
    java.util.Random rnd = new java.util.Random(7);
    for (int d = 0; d < 20; d++) {
      for (int k = 0; k < names.length; k++) {
        if (rnd.nextInt(3) == 0) continue;
        long t = now - d * 86_400_000L - rnd.nextInt(6) * 3_600_000L;
        java.util.UUID u = java.util.UUID.nameUUIDFromBytes(names[k].getBytes());
        stats.connected(u, names[k], srvs[rnd.nextInt(srvs.length)], t);
        stats.tick(java.util.List.of(names).subList(0, 1 + rnd.nextInt(names.length)), t + 1_800_000L);
        stats.disconnected(u, t + (30 + rnd.nextInt(200)) * 60_000L);
      }
    }
    bridge.setStats(stats);
    // Spielerstatistik aus den Welten
    java.util.Random gr = new java.util.Random(11);
    String[] who = {"PixHD", "Tom", "Lena", "Ben", "Freund1", "Mia"};
    for (String srvName : new String[] {"survival", "vanilla", "snapshot"}) {
      for (String n : who) {
        if (gr.nextInt(4) == 0) continue;
        java.util.UUID u = java.util.UUID.nameUUIDFromBytes(n.getBytes());
        Path sf = servers.resolve(srvName + "/world/stats/" + u + ".json");
        Files.createDirectories(sf.getParent());
        Files.writeString(sf, SelfTest19.statsJson(gr.nextInt(900), gr.nextInt(40), gr.nextInt(20000), gr.nextInt(120),
            gr.nextInt(9000), gr.nextInt(50), gr.nextInt(4_000_000), gr.nextInt(3) == 0 ? gr.nextInt(9_000_000) : 0, 0));
        Path ad = servers.resolve(srvName + "/world/advancements/" + u + ".json");
        Files.createDirectories(ad.getParent());
        Files.writeString(ad, SelfTest19.adv(gr.nextInt(60)));
      }
    }
    GameStats gstats = new GameStats(mgr, stats, root.resolve("gamestats.json"), new SelfTest3.NullLogger(), "Europe/Berlin");
    for (String n : who) gstats.seen(java.util.UUID.nameUUIDFromBytes(n.getBytes()), n);
    mgr.setGameStats(gstats);
    gstats.tick();
    Thread.sleep(1500);
    java.lang.reflect.Field uf = UpdateService.class.getDeclaredField("updates"); uf.setAccessible(true);
    @SuppressWarnings("unchecked") Map<String, UpdateChecker.Update> upd = (Map<String, UpdateChecker.Update>) uf.get(mgr.updater());
    upd.put("survival", new UpdateChecker.Update("version", "1.21.4", "26.3", "26.3"));
    st.initAccess("vanilla");
    st.addMember("vanilla", "Freund1");
    // Etappe 4: Moderation, Wartung, Protokoll
    AuditLog audit = new AuditLog(root.resolve("audit.log"), new SelfTest3.NullLogger(), 90);
    ModerationStore mod = new ModerationStore(root.resolve("moderation.json"), new SelfTest3.NullLogger());
    ModerationService tools = new ModerationService(px, mgr, st, mc, mod, audit);
    mc.setTools(tools);
    bridge.setTools(tools);
    mod.addMod("Freund1");
    mod.add(ModerationStore.BAN, "Griefer99", null, "Griefing am Spawn", "PixHD", now - 3_600_000L, 0, "survival");
    mod.add(ModerationStore.MUTE, "Tom", null, "Caps-Spam", "Freund1", now - 600_000L, 7_200_000L, "lobby");
    mod.add(ModerationStore.WARN, "Ben", null, "Bitte keine Werbung", "Freund1", now - 86_400_000L, 0, "delight");
    mod.add(ModerationStore.KICK, "Lena", null, "AFK", "PixHD", now - 2 * 86_400_000L, 0, "survival");
    mod.addReport("Ben", "Tom", "survival", "fliegt mit Hacks herum", now - 900_000L);
    ModerationStore.Report r2 = mod.addReport("Lena", "Griefer99", "survival", "hat mein Haus angezündet", now - 7_200_000L);
    mod.closeReport(r2.id, "PixHD", "gebannt", now - 3_500_000L);
    st.setMaintenance("delight", new NetworkState.Maint(now, now + 5_400_000L, "Modpack-Update", "PixHD"));
    audit.record("PixHD", AuditLog.GAME, "ban", "Griefer99", "dauerhaft Griefing am Spawn");
    audit.record("Freund1", AuditLog.MENU, "mute", "Tom", "2h Caps-Spam");
    audit.record("PixHD", AuditLog.WEB, "maintenance on", "delight", "1h Modpack-Update");
    audit.record("PixHD", AuditLog.DISCORD, "start", "survival", null);
    audit.record("PixHD", AuditLog.WEB, "file save", "survival", "server.properties");
    audit.record("System", AuditLog.SYSTEM, "maintenance off", "Netzwerk", "Zeit abgelaufen");
    WebAccounts acc = new WebAccounts(root.resolve("web.json"));
    mc.setWeb(acc, "https://8gb-default.tail1234.ts.net");
    Web web = new Web(Integer.parseInt(a[0]), acc, mgr, mc, bridge, new SelfTest3.NullLogger());
    web.setModpacks(mpk);
    web.setGameStats(gstats);
    Web pubWeb = Web.publicMap(Integer.parseInt(a[0]) + 1, null, new SelfTest3.NullLogger());
    pubWeb.setGameStats(gstats);
    pubWeb.start();
    web.setTools(tools);
    // Leistung: 7 Tage Beispieldaten
    PerformanceMonitor mon = new PerformanceMonitor(mgr, root.resolve("perf"), new SelfTest3.NullLogger());
    long nowS = now / 1000;
    java.util.Random pr = new java.util.Random(3);
    PerformanceMonitor.Series ps = mon.seriesFor(PerformanceMonitor.serverKey("survival"), PerformanceMonitor.SERVER_FIELDS.size());
    PerformanceMonitor.Series pn = mon.seriesFor(PerformanceMonitor.nodeKey("local"), PerformanceMonitor.HOST_FIELDS.size());
    for (long t = nowS - 7 * 86400; t <= nowS; t += 60) {
      double hour = ((t / 3600) + 1) % 24;
      boolean evening = hour >= 17 && hour <= 23;
      boolean off = hour >= 3 && hour < 9;
      double players = off ? Double.NaN : evening ? 2 + pr.nextInt(4) : pr.nextInt(2);
      double mspt = off ? Double.NaN : 6 + players * 4 + pr.nextGaussian() * 2 + (t > nowS - 5400 && t < nowS - 3000 ? 55 : 0);
      double tps = off ? Double.NaN : Math.min(20, 1000 / Math.max(50, mspt));
      if (!off) {
        ps.add(new double[] {t, tps, mspt, mspt * 1.7, 30 + players * 12 + pr.nextGaussian() * 5, 1800 + players * 150 + pr.nextInt(80), 3400,
            players, 600 + players * 280, 900 + players * 120 + pr.nextInt(40)});
      }
      pn.add(new double[] {t, 18 + (off ? 0 : players * 9) + pr.nextGaussian() * 3, 4200 + (off ? 0 : 2300) + pr.nextInt(150), 7800, 42 + (t - nowS + 7 * 86400) / 86400.0});
    }
    mon.raise(PerformanceMonitor.Kind.LAG, "survival", "🐢 **survival** laggt: TPS 12,4 · 81 ms pro Tick (seit 4 min unter 15)", null);
    mon.event(PerformanceMonitor.Kind.CRASH, "delight", "⚠️ **delight** hat sich unerwartet beendet (zu wenig RAM – vom System beendet)", null);
    mon.setDiscord((x, y) -> { });
    web.setMonitor(mon);
    SetupAssistant su = new SetupAssistant(mgr, st, () -> "https://mcnet.tail1234.ts.net", () -> false, root.resolve("plugins"));
    bridge.setSetup(su);
    su.apply("done", "rules");
    web.start();
    System.out.println("CODE " + acc.createCode("PixHD"));
    System.out.flush();
    Thread.sleep(Long.MAX_VALUE);
  }
}
