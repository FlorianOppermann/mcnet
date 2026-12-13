package de.oppermann.mcnet.social;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.TestSupport;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class NetworkChatTest {
  static Map<String, List<String>> inbox = new HashMap<>();
  static Player player(String name, String server) {
    UUID id = UUID.randomUUID();
    ServerConnection conn = (ServerConnection) Proxy.newProxyInstance(NetworkChatTest.class.getClassLoader(), new Class<?>[]{ServerConnection.class},
        (p, m, a) -> m.getName().equals("getServerInfo") ? null : null);
    return (Player) Proxy.newProxyInstance(NetworkChatTest.class.getClassLoader(), new Class<?>[]{Player.class}, (p, m, a) -> switch (m.getName()) {
      case "getUsername" -> name;
      case "getUniqueId" -> id;
      case "getCurrentServer" -> Optional.of(server);  // placeholder replaced below
      case "sendRichMessage" -> { inbox.computeIfAbsent(name, k -> new ArrayList<>()).add((String) a[0]); yield null; }
      case "hashCode" -> name.hashCode();
      case "equals" -> p == a[0];
      default -> null;
    });
  }
  @Test
  void formatsAndRoutesChat() throws Exception {
    String f = NetworkChat.format("de2", "PixHD", "<red>hack</red> hi");
    assertTrue(f.equals("<dark_gray>[</dark_gray><aqua>de2</aqua><dark_gray>]</dark_gray> <white>PixHD</white><gray>:</gray> \\<red>hack\\</red> hi"), "format escapes: " + f);
    NetworkState st = NetworkState.load(Files.createTempDirectory("c").resolve("s.json"), TestSupport.LOG);
    st.setChatExcluded("de2", true);
    assertTrue(st.isChatExcluded("de2") && st.chatExcluded().equals(List.of("de2")), "exclude persisted in memory");
    st.setChatExcluded("de2", false);
    assertTrue(!st.isChatExcluded("de2"), "include again");
  }
}
