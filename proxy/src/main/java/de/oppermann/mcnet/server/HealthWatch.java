package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Überwachung im Minutentakt: niedrige TPS, volle Platten, Ressourcen-Stand der Container. */
public final class HealthWatch {

  private final ServerManager mgr;

  private int tick;

  private final Map<String, Integer> lowTps = new ConcurrentHashMap<>();

  private final Set<String> tpsAlerted = ConcurrentHashMap.newKeySet();

  private final Map<String, Long> alertAt = new ConcurrentHashMap<>();

  HealthWatch(ServerManager mgr) {
    this.mgr = mgr;
  }

  void monitorTick() {
    tick++;
    if (tick % 2 == 0 && mgr.monitor == null) {
      checkTps(); // ohne Leistungsüberwachung (Tests): einfache TPS-Warnung wie früher
    }
    if (tick % 20 == 1) {
      mgr.executor.execute(this::checkDisks);
    }
    if (tick % 720 == 4) {
      mgr.executor.execute(mgr.updater::checkUpdates);
    }
  }

  private boolean cooldown(String key, long ms) {
    long now = System.currentTimeMillis();
    Long last = alertAt.get(key);
    if (last != null && now - last < ms) {
      return false;
    }
    alertAt.put(key, now);
    return true;
  }

  private void checkTps() {
    for (ManagedServer s : mgr.servers.values()) {
      String cmd = UpdateChecker.tpsCommand(s);
      if (!s.running || cmd == null || mgr.isPending(s.name) || mgr.busy.contains(s.name) || s.rconPassword == null) {
        s.tps = null;
        continue;
      }
      mgr.executor.execute(() -> {
        Double tps;
        try {
          tps = UpdateChecker.parseTps(RconClient.run(mgr.rconHost(s), mgr.rconPort(s), s.rconPassword, List.of(cmd)).get(0));
        } catch (IOException | RuntimeException e) {
          return;
        }
        s.tps = tps;
        if (tps == null) {
          return;
        }
        String t = String.format(Locale.GERMANY, "%.1f", tps);
        if (tps < 15) {
          int n = lowTps.merge(s.name, 1, Integer::sum);
          if (n >= 3 && cooldown("tps:" + s.name, 30 * 60_000L)) {
            tpsAlerted.add(s.name);
            mgr.emit(I18n.shared(() -> I18n.tr("healthwatch.laggt_tps_seit_messungen_unter", "name", s.name, "t", t, "n", n)), null);
          }
        } else {
          lowTps.remove(s.name);
          if (tps >= 18 && tpsAlerted.remove(s.name)) {
            mgr.emit(I18n.shared(() -> I18n.tr("healthwatch.laeuft_wieder_fluessig_tps", "name", s.name, "t", t)), null);
          }
        }
      });
    }
  }

  private void checkDisks() {
    for (NodeRegistry.Node n : mgr.nodes.all()) {
      if (!n.online) {
        continue;
      }
      try {
        int pct = n.files.diskPercent();
        n.diskPercent = pct;
        if (mgr.monitor == null && pct >= 90 && cooldown("disk:" + n.name, 6 * 3600_000L)) {
          mgr.emit(I18n.shared(() -> I18n.tr("healthwatch.platte_auf_ist_zu_voll", "ServerMover", ServerMover.label(n), "pct", pct)), null);
        }
      } catch (IOException | RuntimeException e) {
        mgr.log.debug("Plattenplatz " + n.name + ": " + e.getMessage());
      }
    }
  }

  /** RAM/CPU aller laufenden Server messen (asynchron, alle 30 s). */
  void collectStats() {
    for (ManagedServer s : mgr.servers.values()) {
      if (!s.running) {
        s.usage = null;
        continue;
      }
      mgr.executor.execute(() -> {
        try {
          s.usage = mgr.dockerOf(s).stats(s.container());
        } catch (RuntimeException e) {
          s.usage = null;
        }
      });
    }
  }

  /** "RAM 3,1/7,5 GB · CPU 40 %" oder leer. */
  public static String usageText(ManagedServer s) {
    DockerClient.Usage u = s.usage;
    if (!s.running || u == null) {
      return "";
    }
    return I18n.tr("healthwatch.ram_cpu", "replace", HostStats.gb(u.memMb()).replace(" GB", ""), "gb", HostStats.gb(u.limitMb()), "round", Math.round(u.cpuPercent()));
  }
}
