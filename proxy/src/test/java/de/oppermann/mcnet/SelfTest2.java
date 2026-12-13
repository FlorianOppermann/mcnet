package de.oppermann.mcnet;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.RconClient;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;

public class SelfTest2 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static String err(String v) { try { MinecraftVersions.normalize(v); return null; } catch (UserException e) { return e.getMessage(); } }

  public static void main(String[] a) throws Exception {
    check(err("1.26.3") != null && err("1.26.3").contains("Meintest du 26.3"), "1.26.3 -> " + err("1.26.3"));
    check(err("1.26") != null && err("1.26").contains("Meintest du 26.1?"), "1.26 -> " + err("1.26"));
    check(err("1.22.1") != null, "1.22.1 rejected");
    check(err("5.1") != null, "5.1 rejected");
    check(err("26.3") == null && err("1.21.4") == null && err("1.8.9") == null && err("latest") == null, "valid ones pass");

    // fake RCON server
    ServerSocket ss = new ServerSocket(0);
    List<String> received = new java.util.concurrent.CopyOnWriteArrayList<>();
    Thread t = new Thread(() -> {
      try (Socket s = ss.accept()) {
        InputStream in = s.getInputStream(); OutputStream out = s.getOutputStream();
        RconClient.Packet login = RconClient.read(in);
        out.write(RconClient.encode(0, 0, ""));                       // leeres Vorab-Paket
        out.write(RconClient.encode(login.body().equals("pw") ? login.id() : -1, 2, ""));
        for (int i = 0; i < 2; i++) { RconClient.Packet c = RconClient.read(in); received.add(c.body()); out.write(RconClient.encode(c.id(), 0, "Made " + c.body().substring(3) + " a server operator")); }
      } catch (IOException e) { e.printStackTrace(); }
    });
    t.start();
    List<String> res = RconClient.run("127.0.0.1", ss.getLocalPort(), "pw", List.of("op flo", "op bob"));
    t.join();
    check(received.equals(List.of("op flo", "op bob")) && res.get(1).equals("Made bob a server operator"), "rcon " + res);

    Map<String,String> env = new HashMap<>(Map.of("VELOCITY_FORWARDING_SECRET","x","MCNET_HOST_SERVERS_DIR","/opt/x","MCNET_ADMINS","PixHD"));
    Settings cfg = Settings.fromMap(env);
    check(cfg.connectDelaySeconds() == 5 && cfg.autoOp(), "settings defaults");
    ManagedServer s = new ManagedServer("t", ServerType.PAPER, "26.3", "2G", "x", 1);
    s.rconPassword = "abc";
    String js = Json.write(new ServerManager(null, null, null, cfg).containers().buildSpec(s, "img", Map.of()));
    check(js.contains("RCON_PASSWORD=abc") && js.contains("\"mcnet.rcon\":\"abc\""), "rcon env+label");
    Map<String,Object> c = new LinkedHashMap<>(); c.put("State","running"); c.put("Labels", s.labels());
    check("abc".equals(ManagedServer.fromContainer(c).rconPassword), "rcon label roundtrip");
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }
}
