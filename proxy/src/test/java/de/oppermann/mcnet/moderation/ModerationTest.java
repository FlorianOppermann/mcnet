package de.oppermann.mcnet.moderation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.social.NetworkChat;
import de.oppermann.mcnet.social.Party;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebCommandSource;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

/** Etappe 4: Wartungsmodus, Moderation (Bann/Mute/Kick/Warn, Reports, Team), Protokoll. */
public class ModerationTest {

  static final Map<String, Player> players = new ConcurrentHashMap<>();
  static final Map<String, RegisteredServer> registered = new ConcurrentHashMap<>();
  static final Map<UUID, String> current = new ConcurrentHashMap<>();
  static final Map<String, List<String>> msgs = new ConcurrentHashMap<>();
  static final Map<String, String> kicked = new ConcurrentHashMap<>();
  static final List<String> pluginMsgs = new java.util.concurrent.CopyOnWriteArrayList<>();
  static final List<String> connects = new java.util.concurrent.CopyOnWriteArrayList<>();

  public static RegisteredServer rs(ServerInfo info) {
    return (RegisteredServer) Proxy.newProxyInstance(ModerationTest.class.getClassLoader(), new Class<?>[]{RegisteredServer.class},
        (o, m, a) -> switch (m.getName()) {
          case "getServerInfo" -> info;
          case "getPlayersConnected" -> players.values().stream().filter(p -> info.getName().equals(current.get(p.getUniqueId()))).toList();
          case "ping" -> CompletableFuture.completedFuture(null);
          case "hashCode" -> System.identityHashCode(o); case "equals" -> o == a[0]; case "toString" -> "RS" + info;
          default -> null; });
  }

  static Player player(String name, String server) {
    UUID id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    if (server != null) current.put(id, server);
    List<String> box = msgs.computeIfAbsent(name, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
    Player p = (Player) Proxy.newProxyInstance(ModerationTest.class.getClassLoader(), new Class<?>[]{Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUsername" -> name;
          case "getUniqueId" -> id;
          case "sendRichMessage" -> { box.add(String.valueOf(a[0])); yield null; }
          case "hasPermission" -> false;
          case "isActive" -> !kicked.containsKey(name);
          case "disconnect" -> { kicked.put(name, String.valueOf(a[0])); players.remove(name.toLowerCase()); current.remove(id); yield null; }
          case "getProtocolVersion" -> com.velocitypowered.api.network.ProtocolVersion.MAXIMUM_VERSION;
          case "getVirtualHost" -> Optional.empty();
          case "getCurrentServer" -> Optional.ofNullable(current.get(id)).map(srv -> (ServerConnection) Proxy.newProxyInstance(
              ModerationTest.class.getClassLoader(), new Class<?>[]{ServerConnection.class}, (o2, m2, a2) -> switch (m2.getName()) {
                case "getServerInfo" -> new ServerInfo(srv, InetSocketAddress.createUnresolved(srv, 1));
                case "sendPluginMessage" -> { pluginMsgs.add(name + ":" + new String((byte[]) a2[1], StandardCharsets.UTF_8)); yield true; }
                default -> null; }));
          case "createConnectionRequest" -> {
            RegisteredServer target = (RegisteredServer) a[0];
            yield Proxy.newProxyInstance(ModerationTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ConnectionRequestBuilder.class},
                (o3, m3, a3) -> { if (m3.getName().equals("fireAndForget")) { String n = target.getServerInfo().getName(); connects.add(name + "->" + n); current.put(id, n); } return null; });
          }
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0]; case "toString" -> "Player " + name;
          default -> null; });
    players.put(name.toLowerCase(), p);
    kicked.remove(name);
    return p;
  }

  static ProxyServer proxy() {
    com.velocitypowered.api.scheduler.Scheduler sched = TestSupport.scheduler();
    return (ProxyServer) Proxy.newProxyInstance(ModerationTest.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
        (o, m, a) -> switch (m.getName()) {
          case "getPlayer" -> a[0] instanceof UUID u ? players.values().stream().filter(p -> p.getUniqueId().equals(u)).findFirst()
              : Optional.ofNullable(players.get(String.valueOf(a[0]).toLowerCase()));
          case "getAllPlayers" -> List.copyOf(players.values());
          case "getServer" -> Optional.ofNullable(registered.get(String.valueOf(a[0])));
          case "registerServer" -> { ServerInfo i = (ServerInfo) a[0]; RegisteredServer r = rs(i); registered.put(i.getName(), r); yield r; }
          case "unregisterServer" -> { registered.remove(((ServerInfo) a[0]).getName()); yield null; }
          case "getScheduler" -> sched;
          default -> null; });
  }

  static SimpleCommand.Invocation inv(com.velocitypowered.api.command.CommandSource src, String... args) {
    return (SimpleCommand.Invocation) Proxy.newProxyInstance(ModerationTest.class.getClassLoader(), new Class<?>[]{SimpleCommand.Invocation.class},
        (o, m, a) -> switch (m.getName()) { case "source" -> src; case "arguments" -> args; case "alias" -> "x"; default -> null; });
  }

  static String last(String name) {
    List<String> l = msgs.getOrDefault(name, List.of());
    return l.isEmpty() ? "" : l.get(l.size() - 1);
  }

  static boolean got(String name, String part) {
    return msgs.getOrDefault(name, List.of()).stream().anyMatch(x -> x.contains(part));
  }

  @Test
  void maintenanceModerationAndAudit() throws Exception {
    // ============================================================ Zeit & Dauer
    assertTrue(ModerationStore.parseDuration("30m") == 30 * 60_000L && ModerationStore.parseDuration("2h") == 7_200_000L
        && ModerationStore.parseDuration("3d") == 3 * 86_400_000L && ModerationStore.parseDuration("1w") == 7 * 86_400_000L
        && ModerationStore.parseDuration("1mo") == 30 * 86_400_000L && ModerationStore.parseDuration("2std") == 7_200_000L, "Dauer: 30m/2h/3d/1w/1mo/2std");
    assertTrue(ModerationStore.parseDuration("dauerhaft") == 0 && ModerationStore.parseDuration("perm") == 0, "Dauer: dauerhaft = 0");
    assertTrue(ModerationStore.parseDuration("Spam") == -1 && ModerationStore.parseDuration("0m") == -1 && ModerationStore.parseDuration("12") == -1, "Kein Zeitwort → Teil des Grunds");
    assertTrue(ModerationStore.formatDuration(3 * 86_400_000L).equals("3 Tage") && ModerationStore.formatDuration(7_200_000L).equals("2 Std.")
        && ModerationStore.formatDuration(45 * 60_000L).equals("45 Min.") && ModerationStore.formatDuration(86_400_000L).equals("1 Tag") && ModerationStore.formatDuration(36 * 3_600_000L).equals("36 Std."), "Dauer lesbar");
    assertTrue(ModerationService.formatTime(83456).equals("1:23.45"), "Parkour-Zeit für Discord");

    // ============================================================ Protokoll (Datei, Suche, Aufräumen)
    Path data = Files.createTempDirectory("mod");
    Path auditFile = data.resolve("audit.log");
    long old = System.currentTimeMillis() - 100L * 86_400_000L;
    Files.writeString(auditFile, "{\"t\":" + old + ",\"who\":\"Alt\",\"via\":\"Spiel\",\"action\":\"ban\",\"target\":\"X\"}\n"
        + "kaputt{\n" + "{\"t\":" + (System.currentTimeMillis() - 86_400_000L) + ",\"who\":\"Florian\",\"via\":\"Discord\",\"action\":\"start\",\"target\":\"survival\"}\n");
    AuditLog audit = new AuditLog(auditFile, TestSupport.LOG, 90);
    assertTrue(audit.size() == 1 && !Files.readString(auditFile).contains("Alt") && !Files.readString(auditFile).contains("kaputt"),
        "Protokoll: >90 Tage und kaputte Zeilen entfernt");
    AuditLog.Entry e1 = audit.record("Florian", AuditLog.WEB, "set idle", null, "15\nmehr");
    assertTrue(e1.detail().equals("15 mehr") && Files.readString(auditFile).lines().count() == 2, "Protokoll: angehängt, Zeilenumbrüche entfernt");
    assertTrue(audit.query("survival", null, 0, 10).size() == 1 && audit.query("", "Dashboard", 0, 10).size() == 1
        && audit.query("", null, e1.t(), 10).size() == 1, "Protokoll: Suche, Quelle, ältere laden");

    // ============================================================ Netzwerk aufbauen
    Path servers = Files.createTempDirectory("srv");
    FakeDocker docker = new FakeDocker(servers);
    ProxyServer px = proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", servers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "5", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();
    registered.put("lobby", rs(new ServerInfo("lobby", InetSocketAddress.createUnresolved("lobby", 1))));
    McCommand mc = new McCommand(px, mgr, st, cfg);
    mgr.routing().setAccessCheck(mc::canAccess);
    ModerationStore mod = new ModerationStore(data.resolve("moderation.json"), TestSupport.LOG);
    ModerationService tools = new ModerationService(px, mgr, st, mc, mod, audit);
    mc.setTools(tools);
    LobbyBridge bridge = new LobbyBridge(mgr, mc, st, TestSupport.LOG);
    bridge.setTools(tools);
    tools.setLobbyRefresh(bridge::pushRefresh);
    mgr.routing().setJoinGate(tools::serverDenial);
    NetworkChat chat = new NetworkChat(px, st);
    chat.setMuteCheck(tools::muteText);

    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> {}).get(60, TimeUnit.SECONDS);
    assertTrue(mgr.get("survival").running, "Testserver survival läuft");

    Player florian = player("Florian", "lobby");
    Player mia = player("Mia", "lobby");
    Player tom = player("Tom", "survival");
    Player max = player("Max", "lobby");
    for (Player p : List.of(florian, mia, tom, max)) {
      tools.loginDenial(p); // merkt Name ↔ UUID
    }

    // ============================================================ Team (Moderatoren)
    mc.dispatch(florian, new String[] {"team", "add", "Mia"});
    assertTrue(mod.isMod("mia") && mc.isStaff(mia) && !mc.isAdmin(mia) && got("Mia", "Moderator"), "Admin ernennt Mia zur Moderatorin");
    int before = audit.size();
    mc.dispatch(tom, new String[] {"team", "add", "Tom"});
    assertTrue(!mod.isMod("Tom") && audit.size() == before && last("Tom").contains("nur Admins"), "Spieler darf niemanden ernennen (kein Protokolleintrag)");
    assertTrue(!mc.shortcut("ban", true).hasPermission(inv(tom, "Max")) && mc.shortcut("ban", true).hasPermission(inv(mia, "Max"))
        && mc.shortcut("report", false).hasPermission(inv(tom, "Max")), "/ban nur fürs Team sichtbar (sonst an den Server weitergereicht), /report für alle");

    // ============================================================ Bann
    mc.dispatch(tom, new String[] {"ban", "Max", "1d", "test"});
    assertTrue(mod.active(ModerationStore.BAN, null, "Max", System.currentTimeMillis()) == null && last("Tom").contains("Admins und Moderatoren"), "Spieler kann nicht bannen");
    mc.dispatch(mia, new String[] {"ban", "Florian", "1d"});
    assertTrue(last("Mia").contains("Admin") && !kicked.containsKey("Florian"), "Admins sind vor Banns geschützt");
    mc.dispatch(mia, new String[] {"ban", "Mia"});
    assertTrue(last("Mia").contains("selbst"), "Sich selbst bannen geht nicht");
    mc.dispatch(mia, new String[] {"ban", "Tom", "3d", "Spam", "im", "Chat"});
    ModerationStore.Punishment tb = mod.active(ModerationStore.BAN, null, "Tom", System.currentTimeMillis());
    assertTrue(tb != null && "Spam im Chat".equals(tb.reason) && tb.until - tb.at == 3 * 86_400_000L && tb.uuid != null, "Mia bannt Tom für 3 Tage");
    assertTrue(kicked.getOrDefault("Tom", "").contains("Du bist aus dem Netzwerk gebannt") && kicked.get("Tom").contains("Spam im Chat"), "Tom wird sofort getrennt (Bann-Bildschirm mit Grund)");
    assertTrue(got("Florian", "Tom") && got("Florian", "gebannt"), "Team wird benachrichtigt");
    AuditLog.Entry be = audit.query("ban", null, 0, 1).get(0);
    assertTrue(be.who().equals("Mia") && be.via().equals("Spiel") && "Tom".equals(be.target()) && "3d Spam im Chat".equals(be.detail()), "Bann im Protokoll: " + be);
    Player tom2 = player("Tom", null);
    String deny = tools.loginDenial(tom2);
    assertTrue(deny != null && deny.contains("gebannt") && deny.contains("Spam im Chat") && deny.contains("Mia"), "Login von Tom wird abgelehnt");

    // Moderator gegen Moderator
    mc.dispatch(florian, new String[] {"team", "add", "Lea"});
    mc.dispatch(mia, new String[] {"mute", "Lea", "1h"});
    assertTrue(last("Mia").contains("Moderatoren können nur Admins"), "Moderatoren können andere Moderatoren nicht bestrafen");

    // Entbannen
    mc.dispatch(mia, new String[] {"unban", "tom"});
    assertTrue(tools.loginDenial(tom2) == null && last("Mia").contains("entbannt"), "Entbannen (Name klein geschrieben)");
    mc.dispatch(mia, new String[] {"unban", "Tom"});
    assertTrue(last("Mia").contains("nicht gebannt"), "Doppelt entbannen → Hinweis");
    current.put(tom2.getUniqueId(), "survival");

    // Offline-Bann eines Unbekannten greift beim ersten Login
    mc.dispatch(florian, new String[] {"ban", "Griefer99", "dauerhaft", "Griefing"});
    ModerationStore.Punishment gb = mod.active(ModerationStore.BAN, null, "Griefer99", System.currentTimeMillis());
    assertTrue(gb != null && gb.permanent() && gb.uuid == null && got("Florian", "gerade offline"), "Offline-Bann ohne UUID");
    Player griefer = player("Griefer99", null);
    String gd = tools.loginDenial(griefer);
    assertTrue(gd != null && gd.contains("dauerhaft") && griefer.getUniqueId().toString().equals(gb.uuid), "Erster Login: Bann greift und wird an die UUID gebunden");
    players.remove("griefer99");

    // ============================================================ Mute
    mc.dispatch(mia, new String[] {"mute", "Max", "30m", "Caps"});
    assertTrue(tools.muteText(max) != null && got("Max", "stummgeschaltet") && pluginMsgs.stream().anyMatch(m -> m.startsWith("Max:") && m.contains("\"event\":\"refresh\"")),
        "Max ist stumm, die Lobby lädt seine Infos neu");
    Map<String, Object> meta = Json.obj(bridge.handle(max, "meta", Map.of()));
    assertTrue(String.valueOf(meta.get("muted")).contains("stummgeschaltet") && Boolean.FALSE.equals(meta.get("staff")), "Lobby-Meta: muted");
    Map<String, Object> metaMia = Json.obj(bridge.handle(mia, "meta", Map.of()));
    assertTrue(Boolean.TRUE.equals(metaMia.get("staff")) && Boolean.TRUE.equals(metaMia.get("mod")) && Boolean.FALSE.equals(metaMia.get("admin")), "Lobby-Meta: Moderatorin");
    chat.msgCommand().execute(inv(max, "Florian", "hallo"));
    assertTrue(last("Max").contains("stummgeschaltet") && !got("Florian", "hallo"), "/msg ist für Stumme gesperrt");
    Party party = new Party(px, mgr);
    party.setMuteCheck(tools::muteText);
    String pe = null;
    try { party.chat(max, "hi"); } catch (UserException ex) { pe = ex.getMessage(); }
    assertTrue(pe != null && pe.contains("stumm"), "Party-Chat ist für Stumme gesperrt");
    mc.dispatch(mia, new String[] {"unmute", "Max"});
    assertTrue(tools.muteText(max) == null && got("Max", "wieder schreiben"), "Stummschaltung aufgehoben");

    // ============================================================ Kick & Verwarnung
    mc.dispatch(mia, new String[] {"kick", "Niemand"});
    assertTrue(last("Mia").contains("nicht online"), "Kick nur für Online-Spieler");
    mc.dispatch(mia, new String[] {"warn", "Max"});
    assertTrue(last("Mia").contains("braucht einen Grund"), "Verwarnung ohne Grund abgelehnt");
    mc.dispatch(mia, new String[] {"warn", "Neuling", "Bitte", "keine", "Caps"});
    Player neu = player("Neuling", "lobby");
    tools.onJoin(neu);
    assertTrue(got("Neuling", "Verwarnung") && got("Neuling", "keine Caps"), "Verwarnung für Offline-Spieler kommt beim nächsten Login");
    msgs.get("Neuling").clear();
    tools.onJoin(neu);
    assertTrue(msgs.get("Neuling").isEmpty(), "… und nur einmal");
    mc.dispatch(mia, new String[] {"kick", "Neuling", "AFK"});
    assertTrue(kicked.getOrDefault("Neuling", "").length() > 0, "Kick trennt den Spieler");

    // ============================================================ Reports
    mc.dispatch(tom2, new String[] {"report", "Max", "fliegt", "herum"});
    assertTrue(mod.openReports().size() == 1 && got("Tom", "Report #1") && got("Mia", "Report #1") && got("Florian", "meldet"),
        "Report landet beim Team");
    mc.dispatch(tom2, new String[] {"report", "Max", "schon", "wieder"});
    assertTrue(mod.openReports().size() == 1 && last("Tom").contains("warte"), "Abklingzeit für Reports");
    mc.dispatch(tom2, new String[] {"report", "Tom", "ich"});
    assertTrue(last("Tom").contains("selbst"), "Sich selbst melden geht nicht");
    mc.dispatch(tom2, new String[] {"reports"});
    assertTrue(last("Tom").contains("nur Admins und Moderatoren"), "/reports nur fürs Team");
    mc.dispatch(mia, new String[] {"reports", "close", "1", "ermahnt"});
    assertTrue(mod.openReports().isEmpty() && got("Tom", "bearbeitet") && "ermahnt".equals(mod.report(1).note), "Report erledigt, Melder bekommt Bescheid");

    // ============================================================ Wartung: Netzwerk
    mc.dispatch(mia, new String[] {"maintenance", "on"});
    assertTrue(st.maintenance(null) == null && last("Mia").contains("nur Admins"), "Wartung nur für Admins");
    mc.dispatch(florian, new String[] {"maintenance", "on", "2h", "Update", "auf", "1.21.5"});
    NetworkState.Maint nm = st.maintenance(null);
    assertTrue(nm != null && "Update auf 1.21.5".equals(nm.reason()) && Math.abs(nm.until() - System.currentTimeMillis() - 7_200_000L) < 5000,
        "Netzwerk-Wartung 2 Std. mit Grund");
    assertTrue(kicked.containsKey("Tom") && kicked.containsKey("Max") && !kicked.containsKey("Mia") && !kicked.containsKey("Florian"),
        "Spieler getrennt, Team bleibt");
    String wd = tools.loginDenial(player("Tom", null));
    assertTrue(wd != null && wd.contains("Wartung") && wd.contains("Update auf 1.21.5"), "Login während Wartung abgelehnt");
    assertTrue(tools.loginDenial(mia) == null && tools.loginDenial(florian) == null, "Team kommt trotz Wartung rein");
    assertTrue(tools.maintenanceMotd() != null && tools.maintenanceMotd().contains("Wartung"), "Serverliste zeigt Wartung");
    AuditLog.Entry me = audit.query("maintenance", null, 0, 1).get(0);
    assertTrue(me.action().equals("maintenance on") && "Netzwerk".equals(me.target()) && "2h Update auf 1.21.5".equals(me.detail()), "Wartung im Protokoll");
    Map<String, Object> sv = Json.obj(bridge.handle(florian, "servers", Map.of()));
    assertTrue(sv.get("networkMaintenance") != null, "Dashboard/Lobby sehen die Netzwerk-Wartung");
    mc.dispatch(florian, new String[] {"maintenance", "off"});
    assertTrue(st.maintenance(null) == null && tools.maintenanceMotd() == null, "Wartung beendet");
    long at18 = tools.parseUntil("18:00", System.currentTimeMillis());
    assertTrue(at18 > System.currentTimeMillis() && at18 - System.currentTimeMillis() <= 86_400_000L, "„bis 18:00“ = nächstes 18:00");
    assertTrue(tools.parseUntil("Update", 0) == -1 && tools.parseUntil("dauerhaft", 5) == 0, "Kein Zeitwort / bis auf Weiteres");

    // ============================================================ Wartung: einzelner Server
    Player tom3 = player("Tom", "survival");
    Player max2 = player("Max", "lobby");
    current.put(mia.getUniqueId(), "survival");
    mc.dispatch(florian, new String[] {"maintenance", "survival", "on", "Umbau"});
    assertTrue(st.maintenance("survival") != null && st.maintenance("survival").until() == 0, "Server-Wartung bis auf Weiteres");
    assertTrue("lobby".equals(current.get(tom3.getUniqueId())) && "survival".equals(current.get(mia.getUniqueId())), "Nicht-Team von survival in die Lobby geschickt");
    assertTrue(mgr.routing().joinDenial(max2, "survival") != null && mgr.routing().joinDenial(max2, "survival").contains("Umbau") && mgr.routing().joinDenial(mia, "survival") == null,
        "Beitritt zu survival gesperrt (Team ausgenommen)");
    Map<String, Object> srv = Json.obj(Json.arr(Json.obj(bridge.handle(max2, "servers", Map.of())).get("servers")).get(0));
    assertTrue(srv.get("maintenance") != null, "Serverliste zeigt die Wartung des Servers");
    mc.dispatch(florian, new String[] {"maintenance", "lobby", "on"});
    assertTrue(last("Florian").contains("Netzwerk"), "Lobby-Wartung → Hinweis auf Netzwerk-Wartung");
    // Ablauf
    st.setMaintenance("survival", new NetworkState.Maint(1, System.currentTimeMillis() - 1000, null, "Florian"));
    tools.tick();
    assertTrue(st.serverMaintenance().isEmpty() && audit.query("Zeit abgelaufen", AuditLog.SYSTEM, 0, 5).size() == 1, "Abgelaufene Wartung endet von selbst (Protokoll: System)");

    // ============================================================ Protokoll-Einträge & Ansicht
    assertTrue(McCommand.auditEntry("list", new String[] {"list"}) == null && McCommand.auditEntry("whitelist", new String[] {"whitelist"}) == null
        && McCommand.auditEntry("delete", new String[] {"delete", "x"}) == null, "Anzeigen/Rückfragen landen nicht im Protokoll");
    assertTrue(Arrays.equals(McCommand.auditEntry("whitelist", new String[] {"whitelist", "add", "Ben"}), new String[] {"whitelist add", "Ben", null})
        && Arrays.equals(McCommand.auditEntry("delete", new String[] {"delete", "x", "confirm"}), new String[] {"delete", "x", null})
        && McCommand.auditEntry("plugins", new String[] {"plugins", "x", "search", "we"}) == null, "Protokoll-Einträge je Befehl");
    bridge.handle(florian, "cmd", Map.of("args", List.of("whitelist", "add", "Ben")));
    AuditLog.Entry we = audit.query("whitelist", null, 0, 1).get(0);
    assertTrue(we.via().equals("Lobby-Menü") && "Ben".equals(we.target()), "Klick im Lobby-Menü → Quelle „Lobby-Menü“");
    mc.dispatch(new WebCommandSource("Florian", m -> { }), new String[] {"set", "idle", "20"});
    assertTrue(audit.query("set idle", null, 0, 1).get(0).via().equals("Dashboard"), "Dashboard → Quelle „Dashboard“");
    msgs.get("Florian").clear();
    mc.dispatch(florian, new String[] {"log", "ban"});
    assertTrue(got("Florian", "Protokoll") && got("Florian", "Tom"), "/mc log <suche> zeigt Treffer");
    mc.dispatch(mia, new String[] {"log"});
    assertTrue(last("Mia").contains("nur Admins"), "Protokoll nur für Admins");

    // ============================================================ Lobby-/Dashboard-Daten
    Map<String, Object> md = Json.obj(bridge.handle(mia, "moderation", Map.of()));
    assertTrue(Json.arr(md.get("online")).size() >= 2 && md.get("team") == null && md.get("maintenance") != null, "Moderation-Daten für Moderatoren (ohne Team-Liste)");
    Map<String, Object> mdFull = Json.obj(bridge.handle(new WebCommandSource("Florian", m -> { }), "moderation", Map.of("full", true)));
    assertTrue(Json.arr(mdFull.get("team")).contains("Mia") && !Json.arr(mdFull.get("recent")).isEmpty() && !Json.arr(mdFull.get("reports")).isEmpty(),
        "Dashboard: Team, letzte Strafen, Reports");
    String err = null;
    try { bridge.handle(tom3, "moderation", Map.of()); } catch (UserException ex) { err = ex.getMessage(); }
    assertTrue(err != null, "Spieler bekommen keine Moderationsdaten");
    Map<String, Object> hist = Json.obj(bridge.handle(mia, "history", Map.of("name", "tom")));
    assertTrue("Tom".equals(hist.get("name")) && Json.arr(hist.get("entries")).size() >= 1 && hist.get("ban") == null, "Verlauf von Tom");
    Map<String, Object> ad = Json.obj(bridge.handle(new WebCommandSource("Florian", m -> { }), "audit", Map.of("q", "ban", "limit", 2)));
    assertTrue(Json.arr(ad.get("entries")).size() == 2 && Boolean.TRUE.equals(ad.get("more")), "Dashboard: Protokoll seitenweise");
    err = null;
    try { bridge.handle(mia, "audit", Map.of()); } catch (UserException ex) { err = ex.getMessage(); }
    assertTrue(err != null, "Protokoll-Daten nur für Admins");
    bridge.handle(tom3, "parkour", Map.of("course", "Turm", "ms", 42310, "record", true));
    assertTrue(true, "Parkour-Rekordmeldung angenommen");

    // ============================================================ Speichern & Laden
    ModerationStore mod2 = new ModerationStore(data.resolve("moderation.json"), TestSupport.LOG);
    assertTrue(mod2.isMod("Mia") && mod2.isMod("Lea") && mod2.active(ModerationStore.BAN, null, "griefer99", System.currentTimeMillis()) != null
        && mod2.report(1) != null && !mod2.report(1).open() && mod2.history("Tom").size() >= 1, "moderation.json übersteht einen Neustart");
    NetworkState st2 = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    st.setMaintenance("survival", new NetworkState.Maint(1, 0, "x", "Florian"));
    st2 = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    assertTrue(st2.maintenance("survival") != null && "x".equals(st2.maintenance("survival").reason()), "Wartung übersteht einen Neustart");
    mgr.lifecycle().delete("survival").get(30, TimeUnit.SECONDS);
    assertTrue(st.maintenance("survival") == null, "Server gelöscht → Wartung vergessen");
  }
}
