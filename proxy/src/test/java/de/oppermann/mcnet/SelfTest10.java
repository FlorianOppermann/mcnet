package de.oppermann.mcnet;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.UpdateChecker;
import de.oppermann.mcnet.server.UpdateService;
import de.oppermann.mcnet.social.Party;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.*;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Etappe 3: Updates/TPS, Proxmox, Aufwecken/Schlafen, Umzug, Spieler-Server, Party, Statistik. */
public class SelfTest10 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static String err(Callable<?> r) { try { r.call(); return null; } catch (UserException e) { return e.getMessage(); }
    catch (ExecutionException e) { return Msg.unwrap(e).getMessage(); } catch (Exception e) { return "EX " + e; } }

  // ------------------------------------------------------------ Velocity-Attrappen
  static final Map<String, Player> players = new ConcurrentHashMap<>();
  static final Map<String, RegisteredServer> registered = new ConcurrentHashMap<>();
  static final Map<UUID, String> current = new ConcurrentHashMap<>();
  static final Map<String, List<String>> msgs = new ConcurrentHashMap<>();
  static final List<String> connects = new java.util.concurrent.CopyOnWriteArrayList<>();

  static RegisteredServer rs(ServerInfo info) {
    return (RegisteredServer) Proxy.newProxyInstance(SelfTest10.class.getClassLoader(), new Class<?>[]{RegisteredServer.class},
        (o, m, a) -> switch (m.getName()) {
          case "getServerInfo" -> info;
          case "getPlayersConnected" -> players.values().stream().filter(p -> info.getName().equals(current.get(p.getUniqueId()))).toList();
          case "ping" -> CompletableFuture.completedFuture(null);
          case "hashCode" -> System.identityHashCode(o); case "equals" -> o == a[0]; case "toString" -> "RS" + info;
          default -> null; });
  }

  static Player player(String name, UUID id) {
    List<String> box = msgs.computeIfAbsent(name, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
    Player p = (Player) Proxy.newProxyInstance(SelfTest10.class.getClassLoader(), new Class<?>[]{Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUsername" -> name;
          case "getUniqueId" -> id;
          case "sendRichMessage" -> { box.add(String.valueOf(a[0])); yield null; }
          case "hasPermission" -> false;
          case "isActive" -> true;
          case "getProtocolVersion" -> com.velocitypowered.api.network.ProtocolVersion.MAXIMUM_VERSION;
          case "getVirtualHost" -> Optional.empty();
          case "getCurrentServer" -> Optional.ofNullable(current.get(id)).map(srv -> (ServerConnection) Proxy.newProxyInstance(
              SelfTest10.class.getClassLoader(), new Class<?>[]{ServerConnection.class}, (o2, m2, a2) -> switch (m2.getName()) {
                case "getServerInfo" -> new ServerInfo(srv, InetSocketAddress.createUnresolved(srv, 1)); default -> null; }));
          case "createConnectionRequest" -> {
            RegisteredServer target = (RegisteredServer) a[0];
            yield Proxy.newProxyInstance(SelfTest10.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ConnectionRequestBuilder.class},
                (o3, m3, a3) -> { if (m3.getName().equals("fireAndForget")) { String n = target.getServerInfo().getName(); connects.add(name + "->" + n); current.put(id, n); } return null; });
          }
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0]; case "toString" -> "Player " + name;
          default -> null; });
    players.put(name.toLowerCase(), p);
    return p;
  }

  static ProxyServer proxy() {
    com.velocitypowered.api.scheduler.ScheduledTask task = () -> { };
    com.velocitypowered.api.scheduler.Scheduler.TaskBuilder[] tb = new com.velocitypowered.api.scheduler.Scheduler.TaskBuilder[1];
    tb[0] = new com.velocitypowered.api.scheduler.Scheduler.TaskBuilder() {
      public com.velocitypowered.api.scheduler.Scheduler.TaskBuilder delay(long t, TimeUnit u) { return this; }
      public com.velocitypowered.api.scheduler.Scheduler.TaskBuilder repeat(long t, TimeUnit u) { return this; }
      public com.velocitypowered.api.scheduler.ScheduledTask schedule() { return task; } };
    com.velocitypowered.api.scheduler.Scheduler sched = (plugin, r) -> tb[0];
    return (ProxyServer) Proxy.newProxyInstance(SelfTest10.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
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

  // ------------------------------------------------------------ Proxmox-Attrappe (HTTPS, selbstsigniert)
  static volatile String pveStatus = "running";
  static final List<String> pveCalls = new java.util.concurrent.CopyOnWriteArrayList<>();
  static FakeDocker homelabDocker;

  public static void main(String[] args) {
    try {
      run();
    } catch (Throwable t) {
      t.printStackTrace();
      fails++;
    }
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
    System.exit(fails);
  }

  static void run() throws Exception {
    // ============================================================ Updates & TPS (Parser)
    check("26.3".equals(UpdateChecker.latestPaper("{\"project\":{},\"versions\":{\"26.3\":[\"26.3\",\"26.3-rc1\"],\"1.21\":[\"1.21.4\",\"1.21.3\"]}}")), "Paper: neueste Release-Version");
    check("1.21.4".equals(UpdateChecker.latestPurpur("{\"versions\":[\"1.20.6\",\"1.21.4\",\"1.21.1\"]}")), "Purpur");
    check("26.3".equals(UpdateChecker.latestRelease("{\"latest\":{\"release\":\"26.3\",\"snapshot\":\"26w49a\"}}")), "Mojang-Release");
    check(UpdateChecker.compare("26.3", "1.21.4") > 0 && UpdateChecker.compare("1.21.10", "1.21.9") > 0 && UpdateChecker.compare("1.21", "1.21.0") == 0, "Versionsvergleich");
    UpdateChecker.PackVersion mv = UpdateChecker.latestModrinth("[{\"id\":\"b1\",\"version_number\":\"2.0-beta\",\"version_type\":\"beta\"},{\"id\":\"r1\",\"version_number\":\"1.9\",\"version_type\":\"release\"}]");
    check(mv != null && mv.id().equals("r1") && mv.label().equals("1.9"), "Modrinth: neueste Release (Beta übersprungen)");
    UpdateChecker.PackVersion cf = UpdateChecker.latestCurseForge("{\"data\":[{\"id\":1,\"mainFileId\":555,\"latestFiles\":[{\"id\":555,\"displayName\":\"Craftoria 1.20\"},{\"id\":554,\"displayName\":\"alt\"}]}]}");
    check(cf != null && cf.id().equals("555") && cf.label().equals("Craftoria 1.20"), "CurseForge: Hauptdatei");
    check("craftoria".equals(UpdateChecker.slug(ModpackInstaller.parse("https://www.curseforge.com/minecraft/modpacks/craftoria"))) &&
        "cobblemon-fabric".equals(UpdateChecker.slug(ModpackInstaller.parse("https://modrinth.com/modpack/cobblemon-fabric/version/1.3"))) &&
        "atm10".equals(UpdateChecker.slug(ModpackInstaller.parse("curseforge:atm10"))), "Slug aus Links");
    check(Double.valueOf(19.5).equals(UpdateChecker.parseTps("§6TPS from last 1m, 5m, 15m: §a*19.5, §a20.0, §a20.0")), "TPS Paper");
    check(Double.valueOf(20.0).equals(UpdateChecker.parseTps("Overall : Mean tick time: 2.000 ms. Mean TPS: 20.000")), "TPS Forge");
    check(Double.valueOf(14.5).equals(UpdateChecker.parseTps("Overall: 14.500 TPS (68.97 ms/tick)")), "TPS NeoForge");
    check(UpdateChecker.parseTps("Unknown command") == null, "TPS unbekannt");
    ManagedServer pm = new ManagedServer("x", ServerType.MODPACK, "1.21.1", "6G", "o", 1); pm.loader = "neoforge";
    check("tps".equals(UpdateChecker.tpsCommand(new ManagedServer("p", ServerType.PAPER, "1.21.4", "2G", "o", 1)))
        && "neoforge tps".equals(UpdateChecker.tpsCommand(pm)) && UpdateChecker.tpsCommand(new ManagedServer("f", ServerType.FABRIC, "1.21.4", "2G", "o", 1)) == null, "TPS-Befehl je Typ");

    // ============================================================ Proxmox über HTTPS mit Fingerabdruck
    Path ksDir = Files.createTempDirectory("ks");
    Path ks = ksDir.resolve("pve.p12");
    Process kt = new ProcessBuilder("keytool", "-genkeypair", "-alias", "pve", "-keyalg", "RSA", "-keysize", "2048",
        "-keystore", ks.toString(), "-storetype", "PKCS12", "-storepass", "geheim1", "-keypass", "geheim1",
        "-dname", "CN=pve", "-validity", "5").redirectErrorStream(true).start();
    kt.getInputStream().readAllBytes(); kt.waitFor();
    KeyStore store = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(ks)) { store.load(in, "geheim1".toCharArray()); }
    String fp = HexFormat.ofDelimiter(":").withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(store.getCertificate("pve").getEncoded()));
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(store, "geheim1".toCharArray());
    SSLContext ssl = SSLContext.getInstance("TLS");
    ssl.init(kmf.getKeyManagers(), null, null);
    HttpsServer pve = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    pve.setHttpsConfigurator(new HttpsConfigurator(ssl));
    pve.createContext("/", ex -> {
      String auth = ex.getRequestHeaders().getFirst("Authorization");
      String path = ex.getRequestURI().getPath();
      pveCalls.add(ex.getRequestMethod() + " " + path);
      byte[] body;
      int code = 200;
      if (!"PVEAPIToken=root@pam!mcnet=11111111-2222-3333-4444-555555555555".equals(auth)) { code = 401; body = "{}".getBytes(); }
      else if (path.endsWith("/status/current")) body = ("{\"data\":{\"status\":\"" + pveStatus + "\"}}").getBytes();
      else if (path.endsWith("/status/start")) { pveStatus = "running"; if (homelabDocker != null) homelabDocker.down = false; body = "{\"data\":\"UPID\"}".getBytes(); }
      else if (path.endsWith("/status/shutdown")) { pveStatus = "stopped"; if (homelabDocker != null) homelabDocker.down = true; body = "{\"data\":\"UPID\"}".getBytes(); }
      else { code = 404; body = "{}".getBytes(); }
      ex.sendResponseHeaders(code, body.length); ex.getResponseBody().write(body); ex.close();
    });
    pve.start();
    String pveUrl = "https://127.0.0.1:" + pve.getAddress().getPort();
    String token = "root@pam!mcnet=11111111-2222-3333-4444-555555555555";
    ProxmoxClient px = new ProxmoxClient(pveUrl, token, "pve", 113, "lxc", fp);
    check("running".equals(px.status()) && pveCalls.contains("GET /api2/json/nodes/pve/lxc/113/status/current"), "Proxmox: Status über gepinntes Zertifikat");
    ProxmoxClient wrongFp = new ProxmoxClient(pveUrl, token, "pve", 113, "lxc", "AA".repeat(32));
    check(err(() -> wrongFp.status()) != null, "Proxmox: falscher Fingerabdruck wird abgelehnt");
    ProxmoxClient wrongTok = new ProxmoxClient(pveUrl, "root@pam!mcnet=00000000-2222-3333-4444-555555555555", "pve", 113, "lxc", fp);
    String e401 = err(() -> wrongTok.status());
    check(e401 != null && e401.contains("401"), "Proxmox: falsches Token → klare Meldung");
    check(err(() -> new ProxmoxClient(pveUrl, token, "pve", 113, "lxc", "kurz")) != null, "Fingerabdruck-Format geprüft");

    // ============================================================ Manager mit Hetzner + Homelab (Proxmox)
    Path localServers = Files.createTempDirectory("local");
    FakeDocker localDocker = new FakeDocker(localServers);
    Path homeServers = Files.createTempDirectory("home");
    homelabDocker = new FakeDocker(homeServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px2 = proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", localDocker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "5", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px2, null, new SelfTest3.NullLogger(), cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    mgr.setNetworkState(st);
    List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
    mgr.setEvents((t, l) -> events.add(t));
    Files.writeString(data.resolve("nodes.properties"), String.join("\n",
        "homelab.docker=" + homelabDocker.url(), "homelab.address=100.64.1.2", "homelab.dir=/opt/mcnet-node/servers",
        "homelab.maxram=6G", "homelab.ports=25600-25609", "homelab.proxmox=" + pveUrl, "homelab.proxmox.token=" + token,
        "homelab.proxmox.node=pve", "homelab.proxmox.vmid=113", "homelab.proxmox.fingerprint=" + fp, "homelab.proxmox.idle=15"));
    String nl = mgr.loadNodes(data.resolve("nodes.properties"));
    NodeRegistry.Node home = mgr.nodes().get("homelab");
    check(home != null && home.proxmox != null && home.powerIdleMinutes == 15, "Proxmox in nodes.properties: " + nl);
    mgr.sync();
    // Server auf dem Homelab anlegen
    mgr.create(new ServerManager.CreateRequest("heim", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of("node", "homelab")), m -> {}).get(60, TimeUnit.SECONDS);
    check(homelabDocker.containers.containsKey("mcnet-heim") && mgr.get("heim").running, "Server auf Homelab läuft");
    // stoppen → Knoten idle → herunterfahren
    mgr.stop("heim", "test").get(30, TimeUnit.SECONDS);
    mgr.idleTick();
    check(home.idleSince > 0, "Leerlauf des Knotens erkannt");
    home.idleSince = System.currentTimeMillis() - 16 * 60_000L;
    mgr.idleTick();
    for (int i = 0; i < 50 && !home.poweredOff; i++) Thread.sleep(100);
    check(home.poweredOff && !home.online && "stopped".equals(pveStatus) && pveCalls.stream().anyMatch(c -> c.endsWith("/status/shutdown")), "Knoten nach 15 min heruntergefahren");
    events.clear();
    mgr.idleTick();
    check(events.stream().noneMatch(e -> e.contains("nicht erreichbar")), "Kein Alarm bei gewolltem Herunterfahren");
    check(mgr.get("heim") != null, "Server bleibt bekannt, während der Knoten schläft");
    // Beitreten weckt den Knoten
    mgr.ensureRunning("heim").get(60, TimeUnit.SECONDS);
    check(home.online && !home.poweredOff && "running".equals(pveStatus) && mgr.get("heim").running, "Start weckt Knoten über Proxmox");
    // echter Ausfall (ohne Proxmox) → Alarm
    mgr.stop("heim", "test").get(30, TimeUnit.SECONDS);
    events.clear();
    homelabDocker.down = true;
    mgr.idleTick();
    check(events.stream().anyMatch(e -> e.contains("homelab") && e.contains("nicht erreichbar")), "Alarm bei echtem Ausfall");
    homelabDocker.down = false;
    mgr.idleTick();
    check(events.stream().anyMatch(e -> e.contains("wieder erreichbar")), "Entwarnung bei Rückkehr");

    // ============================================================ Umzug Homelab → Hetzner → Homelab
    Files.createDirectories(homeServers.resolve("heim/world"));
    Files.writeString(homeServers.resolve("heim/world/level.dat"), "WELT");
    mgr.mover().moveServer("heim", "local", m -> {}).get(60, TimeUnit.SECONDS);
    ManagedServer heim = mgr.get("heim");
    check(heim.node.equals("local") && Files.readString(localServers.resolve("heim/world/level.dat")).equals("WELT"), "Umzug nach Hetzner: Welt kopiert");
    check(localDocker.containers.containsKey("mcnet-heim") && !homelabDocker.containers.containsKey("mcnet-heim") && !Files.exists(homeServers.resolve("heim")), "Alter Container/Ordner weg");
    check(registered.get("heim").getServerInfo().getAddress().getHostString().equals("mcnet-heim"), "Velocity-Adresse umgestellt (lokal)");
    String localSpec = Json.write(localDocker.containers.get("mcnet-heim"));
    check(!localSpec.contains("PortBindings") && localSpec.contains("/opt/x/heim:/data"), "Lokaler Container ohne Ports, richtiger Bind");
    mgr.mover().moveServer("heim", "homelab", m -> {}).get(60, TimeUnit.SECONDS);
    check(mgr.get("heim").remote() && Files.readString(homeServers.resolve("heim/world/level.dat")).equals("WELT") && !Files.exists(localServers.resolve("heim"))
        && registered.get("heim").getServerInfo().getAddress().getPort() == mgr.get("heim").port, "Umzug zurück ins Homelab");
    check(events.stream().anyMatch(e -> e.contains("umgezogen")), "Discord-Meldung zum Umzug");
    check(err(() -> mgr.mover().moveServer("heim", "homelab", m -> {})).contains("schon"), "Umzug auf denselben Knoten abgelehnt");
    ManagedServer big = new ManagedServer("riesig", ServerType.PAPER, "1.21.4", "8G", "o", 1);
    java.lang.reflect.Field sf = ServerManager.class.getDeclaredField("servers"); sf.setAccessible(true);
    @SuppressWarnings("unchecked") Map<String, ManagedServer> srvMap = (Map<String, ManagedServer>) sf.get(mgr);
    srvMap.put("riesig", big);
    check(err(() -> mgr.mover().moveServer("riesig", "homelab", m -> {})).contains("Budget"), "Umzug prüft RAM-Budget");
    srvMap.remove("riesig");

    // ============================================================ Update einspielen
    java.lang.reflect.Field uf = UpdateService.class.getDeclaredField("updates"); uf.setAccessible(true);
    @SuppressWarnings("unchecked") Map<String, UpdateChecker.Update> upd = (Map<String, UpdateChecker.Update>) uf.get(mgr.updater());
    upd.put("heim", new UpdateChecker.Update("version", "1.21.4", "26.3", "26.3"));
    mgr.updater().applyUpdate("heim", m -> {}).get(60, TimeUnit.SECONDS);
    String hs = Json.write(homelabDocker.containers.get("mcnet-heim"));
    check(mgr.get("heim").version.equals("26.3") && hs.contains("VERSION=26.3") && hs.contains("java25") && mgr.updater().updateFor("heim") == null, "Update: Version + Java-Image neu");
    ManagedServer pack = new ManagedServer("pack", ServerType.MODPACK, "1.21.1", "4G", "o", 1);
    pack.pack = "modrinth:cobblemon-fabric"; pack.loader = "fabric"; pack.options = new LinkedHashMap<>(Map.of("packversion", "abc123"));
    Map<String, Object> pspec = mgr.containers().buildSpec(pack, "img", pack.options);
    check(Json.write(pspec).contains("MODRINTH_VERSION=abc123"), "Festgehaltene Modrinth-Version im Container");
    pack.pack = "curseforge:craftoria"; pack.loader = "neoforge";
    check(Json.write(mgr.containers().buildSpec(pack, "img", pack.options)).contains("CF_FILE_ID=abc123"), "Festgehaltene CurseForge-Datei im Container");

    // ============================================================ Spieler-Server
    McCommand mc = new McCommand(px2, mgr, st, cfg);
    mgr.routing().setAccessCheck(mc::canAccess);
    Player flo = player("Florian", UUID.randomUUID());
    Player tom = player("Tom", UUID.randomUUID());
    Player ben = player("Ben", UUID.randomUUID());
    Player gast = player(".Gast", new UUID(0, 42));
    mc.dispatch(tom, new String[]{"create", "toms", "paper", "1.21.4"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("Admins")) && mgr.get("toms") == null, "Nicht freigeschaltet → kein Server");
    mc.dispatch(flo, new String[]{"creators", "add", "Tom"});
    check(st.isCreator("tom"), "Freischalten");
    msgs.get("Tom").clear();
    mc.dispatch(tom, new String[]{"create", "toms", "paper", "1.21.4", "ram=4G"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("höchstens 3G")) && mgr.get("toms") == null, "RAM-Limit 3G");
    msgs.get("Tom").clear();
    mc.dispatch(tom, new String[]{"create", "toms", "paper", "1.21.4", "node=homelab"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("node=")), "node= nur für Admins");
    msgs.get("Tom").clear();
    mc.dispatch(tom, new String[]{"create", "toms", "paper", "1.21.4"});
    for (int i = 0; i < 100 && (mgr.get("toms") == null || !mgr.get("toms").running); i++) Thread.sleep(100);
    check(mgr.get("toms") != null && mgr.get("toms").running && st.isPrivate("toms") && mc.isOwner("Tom", "toms"), "Spieler-Server erstellt (privat)");
    check(mgr.get("toms").ram.equals("2G"), "Standard-RAM für Spieler-Server");
    msgs.get("Tom").clear();
    mc.dispatch(tom, new String[]{"create", "toms2", "paper"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("max. 1")), "Kontingent 1 Server");
    check(!mc.canAccess(ben, "toms") && mc.canAccess(tom, "toms") && mc.canAccess(flo, "toms"), "Privat: nur Besitzer + Admins");
    check(!mgr.routing().mayJoin(ben, "toms"), "Velocity sperrt fremde Spieler");
    mc.dispatch(tom, new String[]{"access", "toms", "add", "Ben"});
    check(mc.canAccess(ben, "toms") && st.invitedAnywhere("ben"), "Einladung gibt Zugang (+ Netzwerk ohne Whitelist)");
    mc.dispatch(tom, new String[]{"access", "toms", "add", ".Gast"});
    check(st.isMember("toms", ".Gast"), "Bedrock-Namen mit Punkt");
    msgs.get("Ben").clear();
    mc.dispatch(ben, new String[]{"stop", "toms"});
    check(msgs.get("Ben").stream().anyMatch(m -> m.contains("Besitzer")), "Eingeladene dürfen nicht verwalten");
    mc.dispatch(tom, new String[]{"access", "toms", "open"});
    check(!st.isPrivate("toms") && mc.canAccess(player("Zoe", UUID.randomUUID()), "toms"), "Öffnen");
    mc.dispatch(tom, new String[]{"access", "toms", "private"});
    LobbyBridge bridge = new LobbyBridge(mgr, mc, st, new SelfTest3.NullLogger());
    Player zoe = players.get("zoe");
    Object list = bridge.handle(zoe, "servers", Map.of());
    check(!Json.write(list).contains("\"toms\""), "Lobby: Fremde sehen private Server nicht");
    Object list2 = bridge.handle(tom, "servers", Map.of());
    check(Json.write(list2).contains("\"own\":true") && Json.write(list2).contains("\"access\":\"private\""), "Lobby: Besitzer sieht eigenen Server");
    @SuppressWarnings("unchecked") Map<String, Object> meta = (Map<String, Object>) bridge.handle(tom, "meta", Map.of());
    check(Boolean.TRUE.equals(meta.get("creator")) && Integer.valueOf(0).equals(((Number) meta.get("quota")).intValue()) && "3G".equals(meta.get("maxRam")), "Lobby-Meta für Ersteller");
    mc.dispatch(tom, new String[]{"delete", "toms", "confirm"});
    for (int i = 0; i < 100 && mgr.get("toms") != null; i++) Thread.sleep(100);
    check(mgr.get("toms") == null && !st.hasAccessEntry("toms") && !st.invitedAnywhere("ben"), "Löschen räumt Zugang auf");
    mc.dispatch(flo, new String[]{"creators", "limit", "2", "4G"});
    check(st.playerServers() == 2 && st.playerRamMb() == 4096, "Limits änderbar");
    NetworkState st2 = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    check(st2.isCreator("Tom") && st2.playerRamMb() == 4096, "Freischaltungen gespeichert");

    // ============================================================ Party
    Party party = new Party(px2, mgr);
    current.put(flo.getUniqueId(), "lobby"); current.put(tom.getUniqueId(), "lobby"); current.put(ben.getUniqueId(), "lobby");
    party.command(flo, new String[]{"invite", "Tom"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("/party accept Florian")), "Party-Einladung mit Klick");
    party.command(tom, new String[]{"accept"});
    party.command(flo, new String[]{"invite", "Ben"});
    party.command(ben, new String[]{"accept", "Florian"});
    Party.Group g = party.groupOf(flo.getUniqueId());
    check(g != null && g.members.size() == 3 && g.leader().equals(flo.getUniqueId()), "Party mit 3 Mitgliedern");
    registered.put("heim2", rs(new ServerInfo("heim2", InetSocketAddress.createUnresolved("x", 1))));
    connects.clear();
    current.put(flo.getUniqueId(), "heim2");
    party.onServerConnected(flo, "heim2");
    check(connects.contains("Tom->heim2") && connects.contains("Ben->heim2"), "Mitglieder folgen dem Leiter");
    connects.clear();
    party.onServerConnected(tom, "lobby");
    check(connects.isEmpty(), "Nur der Leiter zieht mit");
    msgs.get("Ben").clear();
    party.command(tom, new String[]{"chat", "Hallo", "zusammen"});
    check(msgs.get("Ben").stream().anyMatch(m -> m.contains("Hallo zusammen")), "Party-Chat");
    party.command(tom, new String[]{"kick", "Ben"});
    check(msgs.get("Tom").stream().anyMatch(m -> m.contains("Leiter")) && g.members.size() == 3, "Nur der Leiter kickt");
    party.leave(flo.getUniqueId(), false);
    check(g.leader().equals(tom.getUniqueId()) && g.members.size() == 2, "Leiter geht → Nächster übernimmt");
    party.command(tom, new String[]{"kick", "Ben"});
    check(party.groupOf(tom.getUniqueId()) == null && party.groupOf(ben.getUniqueId()) == null, "Party mit 1 Person löst sich auf");
    // /invite auf eigenen privaten Server
    mc.dispatch(tom, new String[]{"create", "tom2", "paper", "1.21.4"});
    for (int i = 0; i < 100 && (mgr.get("tom2") == null || !mgr.get("tom2").running); i++) Thread.sleep(100);
    current.put(tom.getUniqueId(), "tom2");
    msgs.get("Ben").clear();
    party.serverInvite(tom, "Ben", mc, st);
    check(st.isMember("tom2", "Ben") && msgs.get("Ben").stream().anyMatch(m -> m.contains("/mc join tom2")), "/invite gibt Zugang + Beitreten-Link");
    current.put(ben.getUniqueId(), "tom2");
    check(err(() -> { party.serverInvite(ben, "Zoe", mc, st); return null; }).contains("Besitzer"), "/invite auf fremdem Privat-Server abgelehnt");

    // ============================================================ Statistik
    PlaytimeStats stats = new PlaytimeStats(data.resolve("stats.json"), new SelfTest3.NullLogger(), "Europe/Berlin");
    long t0 = 1_800_000_000_000L;
    UUID u1 = UUID.randomUUID(), u2 = UUID.randomUUID();
    stats.connected(u1, "Florian", "lobby", t0);
    stats.connected(u1, "Florian", "survival", t0 + 60_000);
    stats.connected(u2, "Tom", "survival", t0);
    stats.tick(List.of("Florian", "Tom"), t0 + 30 * 60_000);
    stats.disconnected(u1, t0 + 2 * 3600_000);
    stats.disconnected(u2, t0 + 3600_000);
    List<Map.Entry<String, Long>> top = stats.top(5);
    check(top.get(0).getKey().equals("Florian") && top.get(0).getValue() == 7200 && top.get(1).getValue() == 3600, "Bestenliste nach Spielzeit");
    PlaytimeStats.PlayerStat fs = stats.player("florian");
    check(fs.servers.get("lobby") == 60 && fs.servers.get("survival") == 7140 && fs.joins == 1, "Zeit pro Server, Besuche");
    Map<String, Object> sum = stats.summary();
    @SuppressWarnings("unchecked") List<Object> heat = (List<Object>) sum.get("heat");
    check(heat.size() == 168 && heat.stream().anyMatch(v -> ((Number) v).doubleValue() == 2.0), "Stoßzeiten-Raster");
    check(Json.write(sum).contains("\"favorite\":\"survival\"") && ((Number) sum.get("totalPlayers")).intValue() == 2, "Zusammenfassung");
    stats.save();
    PlaytimeStats again = new PlaytimeStats(data.resolve("stats.json"), new SelfTest3.NullLogger(), "Europe/Berlin");
    check(again.top(1).get(0).getValue() == 7200, "Statistik gespeichert");
    check(PlaytimeStats.duration(7260).equals("2 h 1 min") && PlaytimeStats.duration(300).equals("5 min"), "Dauer-Text");
    bridge.setStats(stats);
    check(Json.write(bridge.handle(zoe, "stats", Map.of())).contains("2 h"), "Lobby-Bestenliste (öffentlich)");
    check(Json.write(bridge.handle(flo, "stats", Map.of("full", true))).contains("heat"), "Dashboard-Statistik (Admin)");
    check(!Json.write(bridge.handle(zoe, "stats", Map.of("full", true))).contains("heat"), "Volle Statistik nur für Admins");

    // ============================================================ Bedrock-Erkennung (Dialoge)
    @SuppressWarnings("unchecked") Map<String, Object> gm = (Map<String, Object>) bridge.handle(gast, "meta", Map.of());
    check(Boolean.FALSE.equals(gm.get("dialogs")), "Bedrock-Spieler bekommen keine Dialoge");

    pve.stop(0); localDocker.hs.stop(0); homelabDocker.hs.stop(0);
  }
}
