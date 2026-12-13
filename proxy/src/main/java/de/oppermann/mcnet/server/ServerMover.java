package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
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

/** Zieht einen gestoppten Server samt Dateien auf einen anderen Knoten um. */
public final class ServerMover {

  private final ServerManager mgr;

  ServerMover(ServerManager mgr) {
    this.mgr = mgr;
  }

  /** Gestoppten Server samt Welt auf einen anderen Knoten verschieben. */
  public CompletableFuture<Void> moveServer(String name, String target, Consumer<String> progress) {
    ManagedServer s = mgr.worlds.requireStopped(name);
    NodeRegistry.Node from = mgr.nodeOf(s);
    NodeRegistry.Node to = mgr.nodes.get(target);
    if (to == null) {
      throw new UserException("Knoten '" + target + "' gibt es nicht. /mc nodes");
    }
    if (to.name.equals(from.name)) {
      throw new UserException("'" + s.name + "' liegt schon auf " + to.name + ".");
    }
    if (s.direct() && !to.local()) {
      throw new UserException("Server mit Direktverbindung laufen nur auf dem Hauptserver.");
    }
    if (!to.local()) {
      int need = (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)) / 1048576);
      if (need > to.maxRamMb) {
        throw new UserException("'" + s.name + "' braucht " + HostStats.gb(need) + ", das Budget von "
            + to.name + " ist " + HostStats.gb(to.maxRamMb) + ".");
      }
    }
    return mgr.runBusy(s.name, () -> {
      mgr.wake(from, progress);
      mgr.wake(to, progress);
      Path tmp = null;
      String oldNode = s.node;
      int oldPort = s.port;
      int oldRcon = s.rconPort;
      try {
        if (to.files.exists(s.name)) {
          throw new UserException("Auf " + to.name + " gibt es schon einen Ordner '" + s.name + "'.");
        }
        progress.accept("Kopiere " + s.name + " von " + label(from) + " nach " + label(to) + " …");
        if (from.local()) {
          to.files.push(mgr.cfg.serversDir().resolve(s.name), s.name);
        } else if (to.local()) {
          from.files.pull(s.name, mgr.cfg.serversDir().resolve(s.name), r -> true);
        } else {
          tmp = Files.createTempDirectory("mcnet-move-");
          from.files.pull(s.name, tmp, r -> true);
          to.files.push(tmp, s.name);
        }
        String image = mgr.containers().imageFor(s);
        s.node = to.name;
        if (to.local()) {
          s.port = 0;
          s.rconPort = 0;
        } else {
          mgr.allocatePorts(s, to);
        }
        try {
          progress.accept("Lege Container auf " + label(to) + " an …");
          to.docker.create(s.container(), mgr.containers().buildSpec(s, image, s.options), image);
        } catch (RuntimeException e) {
          s.node = oldNode;
          s.port = oldPort;
          s.rconPort = oldRcon;
          try {
            to.files.delete(s.name);
          } catch (IOException | RuntimeException ignored) {
            // best effort
          }
          throw e;
        }
        from.docker.remove(s.container());
        from.files.delete(s.name);
        mgr.unregister(s);
        mgr.register(s);
        mgr.log.info(s.name + " umgezogen: " + oldNode + " → " + to.name);
        mgr.emit("🚚 **" + s.name + "** ist umgezogen: " + label(from) + " → " + label(to), null);
      } catch (IOException e) {
        throw new UserException("Umzug fehlgeschlagen: " + e.getMessage());
      } finally {
        if (tmp != null) {
          try {
            ServerManager.deleteRecursively(tmp);
          } catch (IOException ignored) {
            // egal
          }
        }
      }
    });
  }

  static String label(NodeRegistry.Node n) {
    return n.local() ? "Hetzner" : n.name;
  }
}
