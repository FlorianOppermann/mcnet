package de.oppermann.mcnet.testsupport;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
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

/** Velocity-Attrappen aus dynamischen Proxys: Spieler, registrierte Server, Proxy mit Scheduler. Zustand ist statisch – jede Testklasse läuft in eigener JVM. */
public final class FakeVelocity {
  public static final Map<String, Player> players = new ConcurrentHashMap<>();
  public static final Map<String, RegisteredServer> registered = new ConcurrentHashMap<>();
  public static final Map<UUID, String> current = new ConcurrentHashMap<>();
  public static final Map<String, List<String>> msgs = new ConcurrentHashMap<>();
  public static final List<String> connects = new java.util.concurrent.CopyOnWriteArrayList<>();
  public static RegisteredServer rs(ServerInfo info) {
    return (RegisteredServer) Proxy.newProxyInstance(FakeVelocity.class.getClassLoader(), new Class<?>[]{RegisteredServer.class},
        (o, m, a) -> switch (m.getName()) {
          case "getServerInfo" -> info;
          case "getPlayersConnected" -> players.values().stream().filter(p -> info.getName().equals(current.get(p.getUniqueId()))).toList();
          case "ping" -> CompletableFuture.completedFuture(null);
          case "hashCode" -> System.identityHashCode(o); case "equals" -> o == a[0]; case "toString" -> "RS" + info;
          default -> null; });
  }
  public static Player player(String name, UUID id) {
    List<String> box = msgs.computeIfAbsent(name, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
    Player p = (Player) Proxy.newProxyInstance(FakeVelocity.class.getClassLoader(), new Class<?>[]{Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUsername" -> name;
          case "getUniqueId" -> id;
          case "sendRichMessage" -> { box.add(String.valueOf(a[0])); yield null; }
          case "hasPermission" -> false;
          case "isActive" -> true;
          case "getProtocolVersion" -> com.velocitypowered.api.network.ProtocolVersion.MAXIMUM_VERSION;
          case "getVirtualHost" -> Optional.empty();
          case "getCurrentServer" -> Optional.ofNullable(current.get(id)).map(srv -> (ServerConnection) Proxy.newProxyInstance(
              FakeVelocity.class.getClassLoader(), new Class<?>[]{ServerConnection.class}, (o2, m2, a2) -> switch (m2.getName()) {
                case "getServerInfo" -> new ServerInfo(srv, InetSocketAddress.createUnresolved(srv, 1)); default -> null; }));
          case "createConnectionRequest" -> {
            RegisteredServer target = (RegisteredServer) a[0];
            yield Proxy.newProxyInstance(FakeVelocity.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ConnectionRequestBuilder.class},
                (o3, m3, a3) -> { if (m3.getName().equals("fireAndForget")) { String n = target.getServerInfo().getName(); connects.add(name + "->" + n); current.put(id, n); } return null; });
          }
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0]; case "toString" -> "Player " + name;
          default -> null; });
    players.put(name.toLowerCase(), p);
    return p;
  }
  public static ProxyServer proxy() {
    com.velocitypowered.api.scheduler.Scheduler sched = TestSupport.scheduler();
    return (ProxyServer) Proxy.newProxyInstance(FakeVelocity.class.getClassLoader(), new Class<?>[]{ProxyServer.class},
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

  private FakeVelocity() {
  }
}
