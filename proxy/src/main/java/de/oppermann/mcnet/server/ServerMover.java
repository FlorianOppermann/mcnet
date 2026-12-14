package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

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
      throw new UserException(I18n.tr("servermover.knoten_gibt_es_nicht_mc", "target", target));
    }
    if (to.name.equals(from.name)) {
      throw new UserException(I18n.tr("servermover.liegt_schon_auf", "name", s.name, "name2", to.name));
    }
    if (s.direct() && !to.local()) {
      throw new UserException(I18n.tr("servermover.server_mit_direktverbindung_laufen_nur"));
    }
    if (!to.local()) {
      int need = (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)) / 1048576);
      if (need > to.maxRamMb) {
        throw new UserException(I18n.tr("servermover.braucht_budget_von_ist", "name", s.name, "gb", HostStats.gb(need), "name2", to.name, "gb2", HostStats.gb(to.maxRamMb)));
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
          throw new UserException(I18n.tr("servermover.auf_gibt_es_schon_einen", "name", to.name, "name2", s.name));
        }
        progress.accept(I18n.tr("servermover.kopiere_von_nach", "name", s.name, "label", label(from), "label2", label(to)));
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
          mgr.creator().allocatePorts(s, to);
        }
        try {
          progress.accept(I18n.tr("servermover.lege_container_auf_an", "label", label(to)));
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
        mgr.emit(I18n.shared(() -> I18n.tr("servermover.ist_umgezogen", "name", s.name, "label", label(from), "label2", label(to))), null);
      } catch (IOException e) {
        throw new UserException(I18n.tr("servermover.umzug_fehlgeschlagen", "message", e.getMessage()));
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
