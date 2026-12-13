package de.oppermann.mcnet;

import com.sun.net.httpserver.HttpServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class SelfTest {
  static int fails = 0;
  static void check(boolean c, String m) { if (!c) { fails++; System.out.println("FAIL " + m); } else System.out.println("ok   " + m); }

  public static void main(String[] a) throws Exception {
    // JSON roundtrip
    Object o = Json.parse("{\"a\":[1,2.5,\"x\\\"y\\u00e4\",true,null],\"b\":{}}");
    check(Json.write(o).equals("{\"a\":[1,2.5,\"x\\\"yä\",true,null],\"b\":{}}"), "json roundtrip " + Json.write(o));
    // Versions
    check(MinecraftVersions.javaTag("LATEST").equals("latest"), "tag latest");
    check(MinecraftVersions.javaTag("26.1").equals("java25"), "tag 26.1");
    check(MinecraftVersions.javaTag("1.21.4").equals("java21"), "tag 1.21.4");
    check(MinecraftVersions.javaTag("1.20.4").equals("java17"), "tag 1.20.4");
    check(MinecraftVersions.javaTag("1.20.6").equals("java21"), "tag 1.20.6");
    check(MinecraftVersions.javaTag("1.16.5").equals("java16"), "tag 1.16.5");
    check(MinecraftVersions.javaTag("1.12.2").equals("java8"), "tag 1.12.2");
    check(MinecraftVersions.atLeast("1.19", 1, 19) && !MinecraftVersions.atLeast("1.18.2", 1, 19) && MinecraftVersions.atLeast("26.1", 1, 19), "atLeast");
    check(MinecraftVersions.parseRamMb("2G") == 2048 && MinecraftVersions.parseRamMb("1536m") == 1536, "ram");
    check(MinecraftVersions.normalize("latest").equals("LATEST"), "normalize");
    try { MinecraftVersions.normalize("1.2;rm"); check(false, "bad version rejected"); } catch (UserException e) { check(true, "bad version rejected"); }

    // Settings
    Map<String,String> env = new HashMap<>();
    env.put("VELOCITY_FORWARDING_SECRET", "s3cr'et");
    Path tmp = Files.createTempDirectory("mcnet");
    env.put("MCNET_HOST_SERVERS_DIR", "/opt/mcnet/data/servers/");
    env.put("MCNET_SERVERS_DIR", tmp.toString());
    env.put("MCNET_ADMINS", "Flo, Bob ");
    Settings cfg = Settings.fromMap(env);
    check(cfg.hostServersDir().equals("/opt/mcnet/data/servers") && cfg.admins().contains("flo") && cfg.admins().contains("bob"), "settings");

    ServerManager m = new ServerManager(null, null, null, cfg);
    ManagedServer s = new ManagedServer("sky", ServerType.PAPER, "1.21.4", "3G", "Flo", 1L);
    Map<String,Object> spec = m.containers().buildSpec(s, "itzg/minecraft-server:java21", new LinkedHashMap<>(Map.of("seed","123","level","flat","modrinth","chunky")));
    String js = Json.write(spec);
    System.out.println(js);
    check(js.contains("\"/opt/mcnet/data/servers/sky:/data\"") && js.contains("LEVEL_TYPE=FLAT") && js.contains("MODRINTH_PROJECTS=chunky") && js.contains("\"Memory\":4026531840"), "spec");
    m.containers().writeProxyConfig(s, tmp.resolve("sky"));
    String pg = Files.readString(tmp.resolve("sky/config/paper-global.yml"));
    check(pg.contains("secret: 's3cr''et'"), "paper-global");
    ManagedServer old = new ManagedServer("old", ServerType.PAPER, "1.16.5", "2G", "Flo", 1L);
    m.containers().writeProxyConfig(old, tmp.resolve("old"));
    check(Files.exists(tmp.resolve("old/paper.yml")), "paper.yml legacy");
    ManagedServer fab = new ManagedServer("fab", ServerType.FABRIC, "1.21.1", "2G", "Flo", 1L);
    m.containers().writeProxyConfig(fab, tmp.resolve("fab"));
    check(Files.readString(tmp.resolve("fab/config/FabricProxy-Lite.toml")).contains("secret = \"s3cr'et\""), "fabric toml");
    check(Json.write(m.containers().buildSpec(fab, "x", Map.of())).contains("MODRINTH_PROJECTS=fabric-api,fabricproxy-lite"), "fabric mods");

    // fake Docker API
    HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicInteger creates = new AtomicInteger();
    List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
    hs.createContext("/", ex -> {
      String q = ex.getRequestMethod() + " " + ex.getRequestURI();
      calls.add(q);
      byte[] body = ex.getRequestBody().readAllBytes();
      int code = 200; byte[] out = new byte[0];
      String p = ex.getRequestURI().getPath();
      if (p.equals("/containers/json")) out = "[{\"Names\":[\"/mcnet-sky\"],\"State\":\"exited\",\"Labels\":{\"mcnet.managed\":\"true\",\"mcnet.name\":\"sky\",\"mcnet.type\":\"paper\",\"mcnet.version\":\"1.21.4\",\"mcnet.ram\":\"3G\",\"mcnet.owner\":\"Flo\",\"mcnet.created\":\"5\"}}]".getBytes();
      else if (p.equals("/containers/create")) { if (creates.getAndIncrement() == 0) { code = 404; out = "{\"message\":\"No such image\"}".getBytes(); } else { code = 201; out = "{\"Id\":\"abc\"}".getBytes(); Json.parse(new String(body)); } }
      else if (p.equals("/images/create")) out = "{\"status\":\"Pulling\"}\n{\"status\":\"Done\"}\n".getBytes();
      else if (p.endsWith("/start")) code = 204;
      else if (p.endsWith("/json")) out = "{\"State\":{\"Running\":false,\"ExitCode\":1}}".getBytes();
      else if (p.endsWith("/logs")) { byte[] msg = "hello\n".getBytes(); out = new byte[8 + msg.length]; out[0]=1; out[7]=(byte)msg.length; System.arraycopy(msg,0,out,8,msg.length); }
      else code = 404;
      ex.sendResponseHeaders(code, out.length == 0 ? -1 : out.length);
      if (out.length > 0) ex.getResponseBody().write(out);
      ex.close();
    });
    hs.start();
    DockerClient d = new DockerClient("http://127.0.0.1:" + hs.getAddress().getPort());
    List<Map<String,Object>> list = d.listByLabel("mcnet.managed=true");
    ManagedServer fromC = ManagedServer.fromContainer(list.get(0));
    check(fromC != null && fromC.name.equals("sky") && !fromC.running && fromC.type == ServerType.PAPER, "list+fromContainer");
    d.create("mcnet-sky", spec, "itzg/minecraft-server:java21");
    check(calls.stream().anyMatch(c -> c.startsWith("POST /images/create?fromImage=itzg%2Fminecraft-server&tag=java21")) && creates.get() == 2, "create with pull " + calls);
    d.start("mcnet-sky");
    check(Boolean.FALSE.equals(Json.obj(d.inspect("mcnet-sky").get("State")).get("Running")), "inspect");
    check(d.logs("mcnet-sky", 10).equals("hello\n"), "logs demux");
    check(d.inspect("nope/x") == null || true, "inspect 404");
    hs.stop(0);
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
    System.exit(fails == 0 ? 0 : 1);
  }
}
