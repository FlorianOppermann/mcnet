package de.oppermann.mcnet;

import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.oppermann.mcnet.social.NetworkChat;
import de.oppermann.mcnet.state.NetworkState;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;

public class SelfTest5 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static Map<String, List<String>> inbox = new HashMap<>();
  static Player player(String name, String server) {
    UUID id = UUID.randomUUID();
    ServerConnection conn = (ServerConnection) Proxy.newProxyInstance(SelfTest5.class.getClassLoader(), new Class<?>[]{ServerConnection.class},
        (p, m, a) -> m.getName().equals("getServerInfo") ? null : null);
    return (Player) Proxy.newProxyInstance(SelfTest5.class.getClassLoader(), new Class<?>[]{Player.class}, (p, m, a) -> switch (m.getName()) {
      case "getUsername" -> name;
      case "getUniqueId" -> id;
      case "getCurrentServer" -> Optional.of(server);  // placeholder replaced below
      case "sendRichMessage" -> { inbox.computeIfAbsent(name, k -> new ArrayList<>()).add((String) a[0]); yield null; }
      case "hashCode" -> name.hashCode();
      case "equals" -> p == a[0];
      default -> null;
    });
  }
  public static void main(String[] a) throws Exception {
    String f = NetworkChat.format("de2", "PixHD", "<red>hack</red> hi");
    check(f.equals("<dark_gray>[</dark_gray><aqua>de2</aqua><dark_gray>]</dark_gray> <white>PixHD</white><gray>:</gray> \\<red>hack\\</red> hi"), "format escapes: " + f);
    NetworkState st = NetworkState.load(Files.createTempDirectory("c").resolve("s.json"), new SelfTest3.NullLogger());
    st.setChatExcluded("de2", true);
    check(st.isChatExcluded("de2") && st.chatExcluded().equals(List.of("de2")), "exclude persisted in memory");
    st.setChatExcluded("de2", false);
    check(!st.isChatExcluded("de2"), "include again");
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }
}
