package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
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

/** Zeitgesteuertes: Dauerläufer am Laufen halten, nächtlicher Neustart, geplante Neustarts mit Ankündigung, Knoten schlafen legen und aufwecken (Proxmox). */
public final class ServerScheduler {

  private final ServerManager mgr;

  ServerScheduler(ServerManager mgr) {
    this.mgr = mgr;
  }

  private final Map<String, Long> alwaysOnFailedAt = new ConcurrentHashMap<>();

  private volatile String lastNightlyRestartDay;

  /** Server mit "immer an" starten, falls sie aus sind (Fehlversuche höchstens alle 10 min). */
  void keepAlwaysOnRunning() {
    long now = System.currentTimeMillis();
    for (ManagedServer s : mgr.servers.values()) {
      if (!mgr.alwaysOn(s.name) || s.running || mgr.isPending(s.name) || mgr.busy.contains(s.name)) {
        continue;
      }
      Long failed = alwaysOnFailedAt.get(s.name);
      if (failed != null && now - failed < 600_000) {
        continue;
      }
      mgr.log.info("Starte " + s.name + " (immer an)");
      mgr.ensureRunning(s.name).exceptionally(t -> {
        alwaysOnFailedAt.put(s.name, System.currentTimeMillis());
        mgr.log.warn("Immer-an-Start von " + s.name + " fehlgeschlagen: " + Msg.unwrap(t).getMessage());
        return null;
      });
    }
  }

  /** 5 Minuten vor der eingestellten Uhrzeit: Countdown und Neustart aller laufenden Server. */
  void checkNightlyRestart() {
    NetworkState n = mgr.netState;
    String t = n == null ? null : n.restartTime();
    if (t == null) {
      return;
    }
    java.time.ZonedDateTime now = java.time.ZonedDateTime.now(java.time.ZoneId.of(mgr.cfg.timezone()));
    java.time.LocalTime at = java.time.LocalTime.parse(t);
    java.time.ZonedDateTime target = now.with(at).withSecond(0).withNano(0);
    if (target.isBefore(now)) {
      target = target.plusDays(1); // z. B. 00:02, während es 23:58 ist
    }
    long secs = java.time.Duration.between(now, target).getSeconds();
    String day = target.toLocalDate().toString();
    if (secs > 0 && secs <= 300 && !day.equals(lastNightlyRestartDay)) {
      lastNightlyRestartDay = day;
      for (ManagedServer s : mgr.servers.values()) {
        if (s.running && !mgr.isPending(s.name) && !mgr.busy.contains(s.name)) {
          restart(s.name, (int) secs, "täglicher Neustart").exceptionally(x -> {
            mgr.log.warn("Neustart von " + s.name + " fehlgeschlagen: " + Msg.unwrap(x).getMessage());
            return null;
          });
        }
      }
    }
  }

  /** Nachricht an alle Spieler auf einem Server. */
  private void tell(ManagedServer s, String miniMessage) {
    if (s.registered != null) {
      for (Player p : s.registered.getPlayersConnected()) {
        p.sendRichMessage(miniMessage);
      }
    }
  }

  /**
   * Neustart mit Countdown im Chat. Vanilla-Spieler landen kurz in der Lobby und werden
   * danach automatisch zurückgeholt.
   */
  public CompletableFuture<Void> restart(String name, int delaySeconds, String reason) {
    ManagedServer s = mgr.require(name);
    if (!s.running) {
      return CompletableFuture.failedFuture(new UserException("'" + s.name + "' läuft nicht."));
    }
    int delay = Math.max(0, Math.min(delaySeconds, 3600));
    CompletableFuture<Void> done = new CompletableFuture<>();
    for (int mark : new int[] {300, 120, 60, 30, 10, 5, 3, 2, 1}) {
      if (mark <= delay) {
        mgr.proxy.getScheduler().buildTask(mgr.plugin, () -> tell(s, Msg.PREFIX + "<yellow>Neustart ("
            + Msg.esc(reason) + ") in <white>" + (mark >= 60 ? mark / 60 + " min" : mark + " s")
            + "</white>.</yellow>")).delay(delay - mark, TimeUnit.SECONDS).schedule();
      }
    }
    mgr.emit("🔄 **" + s.name + "** wird neu gestartet (" + DiscordBot.md(reason) + ")"
        + (delay > 0 ? " in " + delay + " s" : ""), null);
    mgr.proxy.getScheduler().buildTask(mgr.plugin, () -> {
      List<java.util.UUID> back = new ArrayList<>();
      if (s.registered != null && !s.type.isModded()) {
        for (Player p : s.registered.getPlayersConnected()) {
          back.add(p.getUniqueId());
        }
      }
      mgr.stop(s.name, reason).thenCompose(v -> mgr.ensureRunning(s.name)).whenComplete((rs, err) -> {
        if (err != null) {
          done.completeExceptionally(err);
          return;
        }
        for (Player p : mgr.proxy.getAllPlayers()) {
          if (back.contains(p.getUniqueId())) {
            p.sendRichMessage(Msg.ok(s.name + " ist wieder da – verbinde …"));
            p.createConnectionRequest(rs).fireAndForget();
          }
        }
        done.complete(null);
      });
    }).delay(delay, TimeUnit.SECONDS).schedule();
    return done;
  }

  /** Knoten mit Proxmox-Steuerung herunterfahren, wenn dort länger nichts läuft. */
  void powerTick() {
    long now = System.currentTimeMillis();
    for (NodeRegistry.Node n : mgr.nodes.remote()) {
      if (n.proxmox == null || !n.online || n.powerIdleMinutes <= 0) {
        n.idleSince = 0;
        continue;
      }
      boolean active = mgr.servers.values().stream().anyMatch(x -> x.node.equals(n.name)
          && (x.running || mgr.isPending(x.name) || mgr.busy.contains(x.name) || mgr.alwaysOn(x.name)));
      if (active) {
        n.idleSince = 0;
        continue;
      }
      if (n.idleSince == 0) {
        n.idleSince = now;
        continue;
      }
      if (now - n.idleSince >= n.powerIdleMinutes * 60_000L) {
        n.idleSince = 0;
        mgr.executor.execute(() -> {
          synchronized (n) {
            try {
              n.proxmox.shutdown();
              n.poweredOff = true;
              n.online = false;
              mgr.log.info("Knoten " + n.name + " heruntergefahren (seit " + n.powerIdleMinutes
                  + " min kein Server aktiv)");
            } catch (IOException | RuntimeException e) {
              mgr.log.warn("Knoten " + n.name + " herunterfahren fehlgeschlagen: " + e.getMessage());
            }
          }
        });
      }
    }
  }

  /** Knoten von Hand hochfahren (/mc nodes wake). */
  public CompletableFuture<Void> wakeNode(String name) {
    NodeRegistry.Node n = mgr.nodes.get(name);
    if (n == null || n.local()) {
      throw new UserException("Knoten '" + name + "' gibt es nicht.");
    }
    return CompletableFuture.runAsync(() -> mgr.wake(n, m -> { }), mgr.executor);
  }
}
