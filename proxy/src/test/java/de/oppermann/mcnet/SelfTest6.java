package de.oppermann.mcnet;

import com.sun.net.httpserver.HttpServer;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;

public class SelfTest6 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  public static void main(String[] a) throws Exception {
    check(DiscordBot.md("a*b_c [x](y) #h").equals("a\\*b\\_c \\[x\\]\\(y\\) \\#h"), "markdown escape " + DiscordBot.md("a*b_c [x](y) #h"));
    List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
    List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
    java.util.concurrent.atomic.AtomicReference<String> extra = new java.util.concurrent.atomic.AtomicReference<>("");
    HttpServer hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hs.createContext("/", ex -> {
      String q = ex.getRequestMethod() + " " + ex.getRequestURI();
      calls.add(q + " auth=" + ex.getRequestHeaders().getFirst("Authorization"));
      bodies.add(new String(ex.getRequestBody().readAllBytes()));
      String out = "{}";
      String path = ex.getRequestURI().getPath();
      if (path.equals("/users/@me")) out = "{\"id\":\"999\",\"username\":\"mcnetbot\"}";
      else if (path.endsWith("/messages") && ex.getRequestMethod().equals("GET") && ex.getRequestURI().getQuery().contains("limit=1")) out = "[{\"id\":\"100\"}]";
      else if (path.endsWith("/messages") && ex.getRequestMethod().equals("GET")) out = "[" + extra.get() + "{\"id\":\"102\",\"content\":\"hi\",\"author\":{\"id\":\"5\",\"username\":\"bob\"}},{\"id\":\"101\",\"content\":\"bot\",\"author\":{\"id\":\"999\",\"bot\":true}}]";
      else if (path.endsWith("/messages") && ex.getRequestMethod().equals("POST")) out = "{\"id\":\"555\"}";
      byte[] b = out.getBytes();
      ex.sendResponseHeaders(200, b.length); ex.getResponseBody().write(b); ex.close();
    });
    hs.start();
    DiscordBot.api = "http://127.0.0.1:" + hs.getAddress().getPort();
    Path dir = Files.createTempDirectory("dc");
    SelfTest3.NullLogger log = new SelfTest3.NullLogger();
    NetworkState st = NetworkState.load(dir.resolve("state.json"), log);
    com.velocitypowered.api.proxy.ProxyServer px = (com.velocitypowered.api.proxy.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
        SelfTest6.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ProxyServer.class},
        (pr, m, args) -> switch (m.getName()) { case "getServer" -> Optional.empty(); case "getAllPlayers" -> List.of(); default -> null; });
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET","x","MCNET_HOST_SERVERS_DIR","/opt/x"));
    ServerManager mgr = new ServerManager(px, null, log, cfg);
    DiscordBot d = new DiscordBot(px, mgr, st, log, dir);
    String r1 = d.reload();
    check(r1.contains("aus") && Files.exists(dir.resolve("discord.properties")), "template created: " + r1);
    Files.writeString(dir.resolve("discord.properties"), "enabled=true\ntoken=TOK\nchat_channel=1234567\nbridge_chat=true\n");
    String r2 = d.reload();
    check(r2.startsWith("Discord aktiv"), "enabled: " + r2);
    String code = d.createLinkCode("Florian");
    extra.set("{\"id\":\"104\",\"content\":\"\",\"author\":{\"id\":\"8\",\"username\":\"leer\"}},"
        + "{\"id\":\"103\",\"content\":\"<@999> !link " + code + "\",\"author\":{\"id\":\"7\",\"username\":\"flo\",\"global_name\":\"Flo\"}},");
    d.event("🟢 **de2** ist online", "line1\nline2");
    Thread.sleep(6500);
    check(calls.stream().anyMatch(c -> c.startsWith("GET /users/@me auth=Bot TOK")), "auth header");
    check(bodies.stream().anyMatch(b -> b.contains("de2** ist online\\n```\\nline1\\nline2\\n```") && b.contains("\"allowed_mentions\":{\"parse\":[]}")), "event posted with logs + no mentions");
    check(calls.stream().anyMatch(c -> c.startsWith("GET /channels/1234567/messages?after=100")), "poll after baseline " + calls);
    check(calls.stream().anyMatch(c -> c.startsWith("POST /channels/1234567/messages")) && "555".equals(st.discordStatusMessage()), "status message created id=" + st.discordStatusMessage());
    check(bodies.stream().anyMatch(b -> b.contains("\"embeds\"") && b.contains("Noch keine Server")), "status embed");
    check("Florian".equals(st.linkedMinecraftName("7")), "link via @mention " + st.linkedMinecraftName("7"));
    check(bodies.stream().anyMatch(b -> b.contains("ist jetzt mit **Florian** verknüpft")), "link reply posted");
    check(d.statusText().startsWith("verbunden"), "status " + d.statusText());
    d.shutdown(); hs.stop(0);
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }
}
