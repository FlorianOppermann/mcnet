package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;

/** Zugriff auf einen Server von außen: Dateien (Dashboard), RCON-Befehle, Konsole und Logs. */
public final class ServerAccess {

  private final ServerManager mgr;

  ServerAccess(ServerManager mgr) {
    this.mgr = mgr;
  }

  private String rel(ManagedServer s, String sub) {
    if (sub == null || sub.isBlank() || sub.equals("/") || sub.equals(".")) {
      return s.name;
    }
    return s.name + "/" + ServerFiles.check(sub);
  }

  public List<ServerFiles.FileInfo> listFiles(String server, String sub) throws IOException {
    ManagedServer s = mgr.require(server);
    return mgr.filesOf(s).list(rel(s, sub));
  }

  public byte[] readFile(String server, String sub, int max) throws IOException {
    ManagedServer s = mgr.require(server);
    return mgr.filesOf(s).read(rel(s, sub), max);
  }

  public void writeFile(String server, String sub, java.io.InputStream in, long size) throws IOException {
    ManagedServer s = mgr.require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException("Dateiname fehlt.");
    }
    mgr.filesOf(s).write(rel(s, sub), in, size);
  }

  public void deleteFile(String server, String sub) throws IOException {
    ManagedServer s = mgr.require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException("Den ganzen Server löschst du mit /mc delete.");
    }
    mgr.filesOf(s).delete(rel(s, sub));
  }

  /** Mehrere RCON-Befehle über eine Verbindung (z. B. Spielerpositionen für die Live-Karte). */
  /** Für Tests: RCON ersetzen. */
  public interface RconFn {
    List<String> run(ManagedServer s, List<String> commands) throws IOException;
  }

  public volatile RconFn rconHook;

  public List<String> rcon(ManagedServer s, List<String> commands) throws IOException {
    RconFn hook = rconHook;
    if (hook != null) {
      return hook.run(s, commands);
    }
    String password = s.rconPassword != null ? s.rconPassword : mgr.readRconPasswordFile(s);
    if (password == null) {
      throw new IOException("Kein RCON-Passwort für " + s.name);
    }
    return RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, commands);
  }

  /** Ist der Knoten des Servers gerade erreichbar (ohne ihn aufzuwecken)? */
  public boolean nodeAwake(ManagedServer s) {
    NodeRegistry.Node n = mgr.nodeOf(s);
    return n.local() || (n.online && !n.poweredOff);
  }

  /** RCON-Befehl (für die Web-Konsole). */
  public CompletableFuture<String> console(String server, String command) {
    ManagedServer s = mgr.require(server);
    return CompletableFuture.supplyAsync(() -> {
      if (!s.running) {
        throw new UserException("'" + s.name + "' läuft nicht.");
      }
      String password = s.rconPassword != null ? s.rconPassword : mgr.readRconPasswordFile(s);
      if (password == null) {
        throw new UserException("Kein RCON-Passwort für " + s.name + " gefunden.");
      }
      try {
        return RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, List.of(command)).get(0);
      } catch (IOException e) {
        throw new UserException("RCON zu " + s.name + " fehlgeschlagen: " + e.getMessage());
      }
    }, mgr.executor);
  }

  public CompletableFuture<String> logsAsync(ManagedServer s, int lines) {
    return CompletableFuture.supplyAsync(() -> mgr.dockerOf(s).logs(s.container(), lines), mgr.executor);
  }
}
