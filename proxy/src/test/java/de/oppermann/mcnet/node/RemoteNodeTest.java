package de.oppermann.mcnet.node;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.Tar;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.Web;
import de.oppermann.mcnet.web.WebAccounts;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

/** Tar, Remote-Knoten (gegen eine nachgebaute Docker-API mit echtem tar/sh), Konten, Web-API. */
class RemoteNodeTest {
  static String err(Callable<?> r) { try { r.call(); return null; } catch (UserException e) { return e.getMessage(); } catch (Exception e) { return "EX " + e; } }

  // ------------------------------------------------------------ Fake-Docker
  static Path backing;               // entspricht /servers auf dem Knoten
  static final Map<String, Map<String, Object>> containers = new ConcurrentHashMap<>();
  static final Map<String, String> jobOut = new ConcurrentHashMap<>();
  static final Map<String, Integer> jobCode = new ConcurrentHashMap<>();
  static final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();

  static void reply(HttpExchange ex, int code, byte[] body) throws IOException {
    if (ex.getRequestMethod().equals("HEAD")) { ex.sendResponseHeaders(code, -1); ex.close(); return; }
    ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
    if (body.length > 0) ex.getResponseBody().write(body);
    ex.close();
  }
  static String q(HttpExchange ex, String k) {
    String query = ex.getRequestURI().getRawQuery();
    if (query == null) return null;
    for (String kv : query.split("&")) { int e = kv.indexOf('='); if (e > 0 && kv.substring(0, e).equals(k)) return java.net.URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8); }
    return null;
  }
  static Path mapPath(String p) { return backing.resolve(p.replaceFirst("^/servers/?", "")); }

  static HttpServer fakeDocker() throws IOException {
    HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hs.setExecutor(Executors.newCachedThreadPool());
    hs.createContext("/", ex -> {
      try {
        String m = ex.getRequestMethod(); String path = ex.getRequestURI().getPath();
        calls.add(m + " " + path + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery()));
        if (path.equals("/_ping")) { reply(ex, 200, "OK".getBytes()); return; }
        if (path.equals("/containers/json")) {
          List<Object> l = new ArrayList<>();
          for (Map.Entry<String, Map<String, Object>> e : containers.entrySet()) {
            Map<String, Object> spec = e.getValue();
            if (spec.get("Labels") instanceof Map<?, ?> lab && "true".equals(lab.get("mcnet.managed")))
              l.add(Map.of("Names", List.of("/" + e.getKey()), "Labels", lab, "State", Boolean.TRUE.equals(spec.get("_running")) ? "running" : "exited", "Status", "x"));
          }
          reply(ex, 200, Json.write(l).getBytes()); return;
        }
        if (path.equals("/containers/create")) {
          String name = q(ex, "name");
          Map<String, Object> spec = Json.obj(Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
          containers.put(name, new LinkedHashMap<>(spec));
          reply(ex, 201, "{\"Id\":\"x\"}".getBytes()); return;
        }
        String[] p = path.split("/");
        if (p.length >= 3 && p[1].equals("containers")) {
          String name = p[2];
          Map<String, Object> c = containers.get(name);
          String op = p.length > 3 ? p[3] : "";
          if (c == null && !op.equals("")) { reply(ex, 404, "{\"message\":\"No such container\"}".getBytes()); return; }
          switch (op) {
            case "json" -> reply(ex, 200, Json.write(Map.of("State", Map.of("Running", Boolean.TRUE.equals(c.get("_running"))), "Config", Map.of("Image", c.get("Image")))).getBytes());
            case "start" -> {
              if (name.startsWith("mcnet-job-")) runJob(name, c); else c.put("_running", true);
              reply(ex, 204, new byte[0]);
            }
            case "stop" -> { c.put("_running", false); reply(ex, 204, new byte[0]); }
            case "wait" -> reply(ex, 200, ("{\"StatusCode\":" + jobCode.getOrDefault(name, 0) + "}").getBytes());
            case "logs" -> reply(ex, 200, jobOut.getOrDefault(name, "").getBytes());
            case "archive" -> archive(ex, m, q(ex, "path"));
            case "" -> { if (m.equals("DELETE")) { containers.remove(name); reply(ex, 204, new byte[0]); } else reply(ex, 404, new byte[0]); }
            default -> reply(ex, 404, new byte[0]);
          }
          return;
        }
        reply(ex, 404, "{\"message\":\"?\"}".getBytes());
      } catch (Exception e) { e.printStackTrace(); reply(ex, 500, ("{\"message\":\"" + e + "\"}").getBytes()); }
    });
    hs.start();
    return hs;
  }

  @SuppressWarnings("unchecked")
  static void runJob(String name, Map<String, Object> c) throws Exception {
    List<String> cmd = new ArrayList<>((List<String>) (List<?>) c.get("Cmd"));
    // /servers → Backing-Ordner (wie der Bind-Mount auf dem Knoten)
    cmd.set(2, cmd.get(2).replace("/servers", backing.toString()));
    if (cmd.get(2).contains("chown")) cmd.set(2, cmd.get(2).replaceAll("chown -R 1000:1000 \"[^\"]*\"", "true"));
    Process pr = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    jobCode.put(name, pr.waitFor());
    jobOut.put(name, out);
  }

  static void archive(HttpExchange ex, String method, String path) throws Exception {
    Path target = mapPath(path);
    switch (method) {
      case "HEAD" -> reply(ex, Files.exists(target) ? 200 : 404, new byte[0]);
      case "GET" -> {
        if (!Files.exists(target)) { reply(ex, 404, "{\"message\":\"not found\"}".getBytes()); return; }
        Process pr = new ProcessBuilder("tar", "-c", "-C", target.getParent().toString(), target.getFileName().toString()).start();
        byte[] b = pr.getInputStream().readAllBytes(); pr.waitFor();
        reply(ex, 200, b);
      }
      case "PUT" -> {
        Files.createDirectories(target);
        Process pr = new ProcessBuilder("tar", "-x", "-C", target.toString()).redirectErrorStream(true).start();
        try (OutputStream o = pr.getOutputStream()) { ex.getRequestBody().transferTo(o); }
        String out = new String(pr.getInputStream().readAllBytes());
        int code = pr.waitFor();
        reply(ex, code == 0 ? 200 : 400, code == 0 ? new byte[0] : ("{\"message\":\"tar: " + out.replace("\"", "'").replace("\n", " ") + "\"}").getBytes());
      }
      default -> reply(ex, 405, new byte[0]);
    }
  }

  @Test
  void remoteNodesAccountsAndWebApi() throws Exception {
    // ============================================================ Tar
    Path src = Files.createTempDirectory("tarsrc");
    String longName = "config/" + "sehr-langer-ordnername-".repeat(6) + "/datei-mit-langem-namen.toml";
    Files.createDirectories(src.resolve(longName).getParent());
    Files.writeString(src.resolve(longName), "lang=ja\n");
    Files.createDirectories(src.resolve("plugins"));
    byte[] big = new byte[70_000]; new Random(1).nextBytes(big);
    Files.write(src.resolve("plugins/x.jar"), big);
    Files.writeString(src.resolve("server.properties"), "motd=Hallo Ü\n");
    Path tarFile = Files.createTempFile("t", ".tar");
    try (Tar.Writer w = new Tar.Writer(Files.newOutputStream(tarFile))) { w.dir("srv"); w.tree(src, "srv"); }
    Path gx = Files.createTempDirectory("gnux");
    Process pr = new ProcessBuilder("tar", "-x", "-f", tarFile.toString(), "-C", gx.toString()).redirectErrorStream(true).start();
    String tout = new String(pr.getInputStream().readAllBytes()); int tcode = pr.waitFor();
    assertTrue(tcode == 0 && Files.readString(gx.resolve("srv/" + longName)).equals("lang=ja\n") && Arrays.equals(Files.readAllBytes(gx.resolve("srv/plugins/x.jar")), big), "GNU tar liest unser Tar (inkl. PAX) " + tout);
    pr = new ProcessBuilder("tar", "--numeric-owner", "-tvf", tarFile.toString()).start();
    String listing = new String(pr.getInputStream().readAllBytes()); pr.waitFor();
    assertTrue(listing.contains("1000/1000"), "uid/gid 1000 im Tar");
    for (String fmt : new String[] {"gnu", "pax", "ustar"}) {
      Path t2 = Files.createTempFile("g", ".tar");
      String nameArg = fmt.equals("ustar") ? "plugins" : ".";
      pr = new ProcessBuilder("tar", "--format=" + fmt, "-c", "-f", t2.toString(), "-C", src.toString(), nameArg).redirectErrorStream(true).start();
      pr.getInputStream().readAllBytes(); pr.waitFor();
      Path out = Files.createTempDirectory("ours");
      try (InputStream in = Files.newInputStream(t2)) { Tar.extract(in, out, null, null); }
      boolean ok = Arrays.equals(Files.readAllBytes(out.resolve("plugins/x.jar")), big)
          && (fmt.equals("ustar") || Files.readString(out.resolve(longName)).equals("lang=ja\n"));
      assertTrue(ok, "wir lesen GNU-tar --format=" + fmt);
    }
    Path evil = Files.createTempFile("evil", ".tar");
    try (Tar.Writer w = new Tar.Writer(Files.newOutputStream(evil))) { w.file("../../evil.txt", "x".getBytes()); }
    Path ex1 = Files.createTempDirectory("ex1");
    assertTrue(err(() -> { try (InputStream in = Files.newInputStream(evil)) { return Tar.extract(in, ex1, null, null); } }) != null
        && !Files.exists(ex1.getParent().resolve("evil.txt")), "Tar-Slip blockiert");

    // ============================================================ Remote-Knoten
    backing = Files.createTempDirectory("node-servers");
    HttpServer hs = fakeDocker();
    String dockerUrl = "http://127.0.0.1:" + hs.getAddress().getPort();
    DockerClient dc = new DockerClient(dockerUrl);
    ServerFiles.Remote rf = new ServerFiles.Remote(dc, "/opt/mcnet-node/servers");
    Files.createDirectories(backing.resolve("alpha/plugins"));
    Files.writeString(backing.resolve("alpha/plugins/a.jar"), "A");
    Files.writeString(backing.resolve("alpha/server.properties"), "x=1\n");
    Files.createDirectories(backing.resolve("alpha/world/region"));
    Files.writeString(backing.resolve("alpha/world/level.dat"), "L");
    Files.createDirectories(backing.resolve("alpha/logs"));
    Files.writeString(backing.resolve("alpha/logs/latest.log"), "Starting minecraft server version 1.21.4\n");
    assertTrue(rf.exists("alpha/server.properties") && !rf.exists("alpha/nope"), "remote exists (HEAD)");
    List<ServerFiles.FileInfo> li = rf.list("alpha");
    assertTrue(li.size() == 4 && li.get(0).dir() && li.stream().anyMatch(f -> f.name().equals("server.properties") && f.size() == 4), "remote list " + li);
    assertTrue(rf.list("gibtsnicht").isEmpty(), "remote list leer");
    assertTrue(new String(rf.read("alpha/server.properties", 100)).equals("x=1\n") && rf.read("alpha/nope", 10) == null, "remote read");
    rf.write("alpha/config/neu.yml", new ByteArrayInputStream("neu: ja\n".getBytes()), 8);
    assertTrue(Files.readString(backing.resolve("alpha/config/neu.yml")).equals("neu: ja\n"), "remote write (mit Ordner)");
    Path stage = Files.createTempDirectory("stage");
    Files.createDirectories(stage.resolve("mods")); Files.writeString(stage.resolve("mods/m.jar"), "M");
    rf.push(stage, "beta");
    assertTrue(Files.readString(backing.resolve("beta/mods/m.jar")).equals("M"), "remote push in neuen Ordner");
    Path pulled = Files.createTempDirectory("pulled");
    rf.pull("alpha", pulled, r -> !r.startsWith("world"));
    assertTrue(Files.exists(pulled.resolve("plugins/a.jar")) && !Files.exists(pulled.resolve("world")), "remote pull mit Filter");
    rf.copyServer("alpha", "gamma");
    assertTrue(Files.exists(backing.resolve("gamma/world/level.dat")) && !Files.exists(backing.resolve("gamma/logs")), "remote copyServer ohne logs");
    rf.move("gamma/world", "gamma/world.old-1");
    assertTrue(Files.exists(backing.resolve("gamma/world.old-1/level.dat")), "remote move");
    rf.delete("gamma");
    assertTrue(!Files.exists(backing.resolve("gamma")), "remote delete");
    assertTrue(err(() -> { rf.delete("../etc"); return null; }) != null, "remote Pfad-Schutz");
    assertTrue(containers.keySet().stream().noneMatch(n -> n.startsWith("mcnet-job-")), "Hilfscontainer aufgeräumt");
    assertTrue(containers.containsKey("mcnet-files"), "Datei-Helfer angelegt");

    // ============================================================ Manager mit Homelab-Knoten
    com.velocitypowered.api.proxy.server.RegisteredServer rs = (com.velocitypowered.api.proxy.server.RegisteredServer) java.lang.reflect.Proxy.newProxyInstance(
        RemoteNodeTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.server.RegisteredServer.class},
        (o, mm, args) -> switch (mm.getName()) { case "ping" -> CompletableFuture.completedFuture(null); case "getPlayersConnected" -> List.of(); default -> null; });
    List<Object> registered = new ArrayList<>();
    com.velocitypowered.api.proxy.ProxyServer px = (com.velocitypowered.api.proxy.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
        RemoteNodeTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ProxyServer.class},
        (o, mm, args) -> switch (mm.getName()) { case "getServer" -> Optional.empty(); case "getAllPlayers" -> List.of();
          case "registerServer" -> { registered.add(args[0]); yield rs; } default -> null; });
    HttpServer localDocker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    localDocker.createContext("/", ex -> reply(ex, ex.getRequestURI().getPath().equals("/containers/json") ? 200 : 404,
        ex.getRequestURI().getPath().equals("/containers/json") ? "[]".getBytes() : "{\"message\":\"no\"}".getBytes()));
    localDocker.start();
    Path localServers = Files.createTempDirectory("local-servers");
    Path data = Files.createTempDirectory("plugindata");
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", "http://127.0.0.1:" + localDocker.getAddress().getPort(), "MCNET_ADMINS", "Florian", "MCNET_AUTO_OP", "false"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    Files.writeString(data.resolve("nodes.properties"), "homelab.docker=" + dockerUrl + "\nhomelab.address=100.64.1.2\nhomelab.dir=/opt/mcnet-node/servers\nhomelab.maxram=5G\nhomelab.ports=25600-25603\n");
    String nl = mgr.loadNodes(data.resolve("nodes.properties"));
    assertTrue(nl.contains("homelab") && mgr.nodes().get("homelab") != null && mgr.nodes().get("homelab").maxRamMb == 5120, "nodes.properties geladen: " + nl);
    assertTrue(err(() -> { mgr.creator().validate(new ServerManager.CreateRequest("x", ServerType.PAPER, "1.21.4", "2G", "o", Map.of("node", "mond"))); return null; }).contains("mond"), "unbekannter Knoten abgelehnt");
    String version = "1.21.4";
    RegisteredServerHolder h = new RegisteredServerHolder();
    mgr.creator().create(new ServerManager.CreateRequest("heim", ServerType.PAPER, version, "2G", "Florian", Map.of("node", "homelab", "mode", "creative")), m -> {}).get(60, TimeUnit.SECONDS);
    Map<String, Object> spec = containers.get("mcnet-heim");
    String js = Json.write(spec);
    assertTrue(spec != null && js.contains("\"HostIp\":\"100.64.1.2\"") && js.contains("\"HostPort\":\"25600\"") && js.contains("\"HostPort\":\"25601\""), "Ports nur auf Tailscale-IP: " + js.substring(0, Math.min(js.length(), 0)));
    assertTrue(js.contains("/opt/mcnet-node/servers/heim:/data") && js.contains("\"mcnet.node\":\"homelab\"") && js.contains("\"mcnet.port\":\"25600\"") && js.contains("\"NetworkMode\":\"bridge\""), "Bind + Labels für Knoten");
    assertTrue(!js.contains("\"node\":"), "node nicht in Optionen doppelt");
    assertTrue(Files.readString(backing.resolve("heim/config/paper-global.yml")).contains("geheim"), "Proxy-Config zum Knoten übertragen");
    assertTrue(registered.stream().anyMatch(o -> o.toString().contains("100.64.1.2") && o.toString().contains("25600")), "Velocity kennt Server unter Tailscale-IP:Port " + registered);
    ManagedServer heim = mgr.get("heim");
    assertTrue(heim != null && heim.remote() && heim.running, "Server läuft auf Knoten");
    // zweiter Server: Ports 25602/25603, dritter → keine Ports mehr; RAM-Budget 5G
    assertTrue(err(() -> mgr.creator().create(new ServerManager.CreateRequest("heim2", ServerType.PAPER, version, "5G", "Florian", Map.of("node", "homelab")), m -> {}).get(30, TimeUnit.SECONDS)).contains("RAM"), "RAM-Budget des Knotens greift");
    mgr.lifecycle().stop("heim", "test").get(30, TimeUnit.SECONDS);
    mgr.sync();
    assertTrue(mgr.get("heim") != null && mgr.get("heim").node.equals("homelab") && mgr.get("heim").port == 25600, "sync liest Knoten-Server zurück");
    assertTrue(mgr.plugins().installedPlugins("heim").isEmpty(), "Plugin-Liste über Knoten");
    mgr.access().writeFile("heim", "plugins/test.jar", new ByteArrayInputStream("J".getBytes()), 1);
    assertTrue(mgr.plugins().installedPlugins("heim").equals(List.of("test.jar")) && mgr.plugins().removePlugin("heim", "test.jar") && mgr.plugins().installedPlugins("heim").isEmpty(), "Plugin hinzufügen/entfernen über Knoten");
    Path zip = Files.createTempFile("w", ".zip");
    try (java.util.zip.ZipOutputStream zo = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
      zo.putNextEntry(new java.util.zip.ZipEntry("MeineWelt/level.dat")); zo.write("NEU".getBytes()); zo.closeEntry(); }
    Files.createDirectories(backing.resolve("heim/world")); Files.writeString(backing.resolve("heim/world/level.dat"), "ALT");
    mgr.worlds().installWorldZip("heim", zip).get(30, TimeUnit.SECONDS);
    boolean oldKept; try (var st = Files.list(backing.resolve("heim"))) { oldKept = st.anyMatch(pp -> pp.getFileName().toString().startsWith("world.old-")); }
    assertTrue(Files.readString(backing.resolve("heim/world/level.dat")).equals("NEU") && oldKept, "Welt-Upload auf Knoten (alte Welt aufgehoben)");
    mgr.cloneServer("heim", "heimkopie", "Florian", m -> {}).get(60, TimeUnit.SECONDS);
    assertTrue(Files.readString(backing.resolve("heimkopie/world/level.dat")).equals("NEU") && Json.write(containers.get("mcnet-heimkopie")).contains("\"HostPort\":\"25602\""), "Klonen auf demselben Knoten");
    mgr.lifecycle().stop("heimkopie", "test").get(30, TimeUnit.SECONDS);
    mgr.worlds().reset("heimkopie", m -> {}).get(30, TimeUnit.SECONDS);
    assertTrue(!Files.exists(backing.resolve("heimkopie/world")), "Zurücksetzen auf Knoten");
    mgr.lifecycle().delete("heimkopie").get(30, TimeUnit.SECONDS);
    assertTrue(!Files.exists(backing.resolve("heimkopie")) && !containers.containsKey("mcnet-heimkopie"), "Löschen auf Knoten");
    Templates tp = new Templates(data);
    mgr.setTemplates(tp);
    tp.save(new Templates.Template("heimvorlage", "paper", version, "2G", Map.of(), true, false, "heim", 1));
    mgr.worlds().snapshotTemplate("heim", "heimvorlage", false).get(30, TimeUnit.SECONDS);
    assertTrue(Files.exists(tp.filesDir("heimvorlage").resolve("server.properties")) || Files.exists(tp.filesDir("heimvorlage").resolve("config/paper-global.yml")), "Vorlage aus Knoten-Server");
    assertTrue(!Files.exists(tp.filesDir("heimvorlage").resolve("world")), "Vorlage ohne Welt");
    // Knoten fällt aus → Server bleiben bekannt
    hs.stop(0);
    mgr.nodes().get("homelab").online = true;
    try { mgr.sync(); } catch (RuntimeException e) { assertTrue(false, "sync darf bei totem Knoten nicht werfen: " + e); }
    assertTrue(mgr.get("heim") != null && !mgr.nodes().get("homelab").online, "Knoten offline: Server bleibt bekannt");
    assertTrue(err(() -> mgr.lifecycle().ensureRunning("heim").get(10, TimeUnit.SECONDS)) != null, "Start bei totem Knoten → Fehler");

    // ============================================================ Konten
    WebAccounts acc = new WebAccounts(data.resolve("web-accounts.json"));
    String code = acc.createCode("Florian");
    assertTrue(code.matches("[A-Z2-9]{4}-[A-Z2-9]{4}"), "Code-Format " + code);
    assertTrue(err(() -> acc.register(code, "kurz")) != null, "zu kurzes Passwort");
    String code2 = acc.createCode("Florian");
    assertTrue(err(() -> acc.register(code, "langespasswort")) != null, "alter Code ungültig nach neuem");
    assertTrue("Florian".equals(acc.register(code2.replace("-", "").toLowerCase(), "langespasswort")), "Registrierung (Code ohne Strich, klein)");
    assertTrue(err(() -> acc.register(code2, "langespasswort")) != null, "Code nur einmal");
    String tok = acc.login("florian", "langespasswort", "1.2.3.4");
    assertTrue("Florian".equals(acc.session(tok)), "Login + Sitzung");
    assertTrue(err(() -> acc.login("Florian", "falsch!!!", "1.2.3.4")) != null, "falsches Passwort");
    WebAccounts acc2 = new WebAccounts(data.resolve("web-accounts.json"));
    assertTrue(acc2.names().equals(List.of("Florian")) && acc2.session(tok) == null, "Konten gespeichert, Sitzungen nicht");
    assertTrue(!Files.readString(data.resolve("web-accounts.json")).contains("langespasswort"), "Passwort nicht im Klartext");
    for (int i = 0; i < 10; i++) { int n = i; err(() -> acc2.login("Florian", "falsch" + n, "9.9.9.9")); }
    assertTrue(err(() -> acc2.login("Florian", "langespasswort", "9.9.9.9")).contains("Fehlversuche"), "Bremse nach 10 Fehlversuchen");

    // ============================================================ Web-API
    Path localSrv = Files.createDirectories(localServers.resolve("lokal"));
    Files.writeString(localSrv.resolve("server.properties"), "motd=a\n");
    ManagedServer lokal = new ManagedServer("lokal", ServerType.PAPER, version, "2G", "Florian", 1);
    java.lang.reflect.Field f = ServerManager.class.getDeclaredField("servers"); f.setAccessible(true);
    ((Map<String, ManagedServer>) f.get(mgr)).put("lokal", lokal);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    McCommand mc = new McCommand(px, mgr, st, cfg);
    LobbyBridge bridge = new LobbyBridge(mgr, mc, st, TestSupport.LOG);
    WebAccounts wacc = new WebAccounts(data.resolve("web2.json"));
    mc.setWeb(wacc, "https://test.ts.net");
    int port;
    try (java.net.ServerSocket s0 = new java.net.ServerSocket(0)) { port = s0.getLocalPort(); }
    Web web = new Web(port, wacc, mgr, mc, bridge, TestSupport.LOG);
    web.start();
    HttpClient hc = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    String base = "http://127.0.0.1:" + port;
    java.util.function.BiFunction<String, String, HttpResponse<String>> get = (path, cookie) -> {
      try { HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)); if (cookie != null) b.header("Cookie", cookie);
        return hc.send(b.build(), HttpResponse.BodyHandlers.ofString()); } catch (Exception e) { throw new RuntimeException(e); } };
    HttpResponse<String> r = get.apply("/", null);
    assertTrue(r.statusCode() == 200 && r.body().contains("/app.js") && r.headers().firstValue("content-security-policy").orElse("").contains("default-src 'self'"), "Startseite + CSP");
    assertTrue(get.apply("/app.js", null).body().contains("mcnet Dashboard"), "app.js ausgeliefert");
    assertTrue(get.apply("/../etc/passwd", null).statusCode() == 404, "keine beliebigen Dateien");
    assertTrue(get.apply("/api/me", null).statusCode() == 401, "ohne Login 401");
    HttpResponse<String> nr = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/register")).POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(nr.statusCode() == 403, "POST ohne X-Mcnet → 403");
    java.util.function.BiFunction<String, String, HttpResponse<String>> post = (path, json) -> {
      try { return hc.send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Mcnet", "1").header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString()); } catch (Exception e) { throw new RuntimeException(e); } };
    String nc = wacc.createCode("Gast");
    HttpResponse<String> gr = post.apply("/api/register", "{\"code\":\"" + nc + "\",\"password\":\"gastgast123\"}");
    assertTrue(gr.statusCode() == 403 && wacc.names().isEmpty(), "Nicht-Admin bekommt kein Konto");
    String fc = wacc.createCode("Florian");
    HttpResponse<String> rr = post.apply("/api/register", "{\"code\":\"" + fc + "\",\"password\":\"geheimespw\"}");
    String setCookie = rr.headers().firstValue("set-cookie").orElse("");
    assertTrue(rr.statusCode() == 200 && setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Strict"), "Registrierung setzt sicheres Cookie");
    String cookie = setCookie.split(";")[0];
    assertTrue(get.apply("/api/me", cookie).body().contains("Florian"), "/api/me mit Cookie");
    java.util.function.BiFunction<String, String, HttpResponse<String>> postC = (path, json) -> {
      try { return hc.send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Mcnet", "1").header("Cookie", cookie)
          .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString()); } catch (Exception e) { throw new RuntimeException(e); } };
    HttpResponse<String> ar = postC.apply("/api/action", "{\"action\":\"settings\"}");
    assertTrue(ar.statusCode() == 200 && ar.body().contains("\"maxrunning\""), "Aktion settings");
    HttpResponse<String> sr = postC.apply("/api/action", "{\"action\":\"servers\"}");
    assertTrue(sr.body().contains("\"heim\"") && sr.body().contains("\"node\":\"homelab\""), "Serverliste mit Knoten");
    postC.apply("/api/action", "{\"action\":\"cmd\",\"args\":[\"set\",\"idle\",\"17\"]}");
    Thread.sleep(200);
    HttpResponse<String> fr = get.apply("/api/feed?after=0", cookie);
    assertTrue(fr.body().contains("idle") && mgr.settings().idleMinutes() == 17, "Befehl über Web + Feed: " + fr.body());
    HttpResponse<String> fl = get.apply("/api/files?server=lokal&path=", cookie);
    assertTrue(fl.body().contains("server.properties"), "Dateiliste");
    HttpResponse<String> up = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/file?server=lokal&path=plugins/neu.jar")).header("X-Mcnet", "1").header("Cookie", cookie)
        .PUT(HttpRequest.BodyPublishers.ofByteArray(big)).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(up.statusCode() == 200 && Arrays.equals(Files.readAllBytes(localSrv.resolve("plugins/neu.jar")), big), "Upload");
    // chunked Upload (Größe unbekannt)
    HttpResponse<String> upc = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/file?server=lokal&path=config/c.yml")).header("X-Mcnet", "1").header("Cookie", cookie)
        .PUT(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream("chunk: ja\n".getBytes()))).build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(upc.statusCode() == 200 && Files.readString(localSrv.resolve("config/c.yml")).equals("chunk: ja\n"), "chunked Upload " + upc.body());
    assertTrue(get.apply("/api/file?server=lokal&path=server.properties", cookie).body().contains("motd=a"), "Datei lesen");
    assertTrue(get.apply("/api/file?server=lokal&path=../../etc/passwd", cookie).statusCode() == 400, "Pfad-Schutz in der API");
    HttpResponse<String> del = hc.send(HttpRequest.newBuilder(URI.create(base + "/api/file?server=lokal&path=plugins/neu.jar")).header("X-Mcnet", "1").header("Cookie", cookie).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    assertTrue(del.statusCode() == 200 && !Files.exists(localSrv.resolve("plugins/neu.jar")), "Datei löschen");
    HttpResponse<String> nodesR = get.apply("/api/nodes", cookie);
    assertTrue(nodesR.body().contains("\"homelab\"") && nodesR.body().contains("\"online\":false"), "Knotenliste");
    st.removeAdmin("Florian");
    Settings noAdmin = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x", "MCNET_ADMINS", "Jemand"));
    mgr.applySettings(noAdmin);
    assertTrue(get.apply("/api/me", cookie).statusCode() == 403, "Admin-Rechte weg → Zugriff weg");
    web.stop();

  }

  static final class RegisteredServerHolder { }
}
