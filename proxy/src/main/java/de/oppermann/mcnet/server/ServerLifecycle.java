package de.oppermann.mcnet.server;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Lebenszyklus eines Servers: starten (inkl. Knoten wecken, Ops, Whitelist), warten bis bereit, Version erkennen,
 * stoppen, löschen.
 */
public final class ServerLifecycle {

  private final ServerManager mgr;

  ServerLifecycle(ServerManager mgr) {
    this.mgr = mgr;
  }

  public CompletableFuture<RegisteredServer> ensureRunning(String name) {
    ManagedServer s = mgr.get(name);
    if (s == null) {
      return CompletableFuture.failedFuture(
          new UserException(I18n.tr("serverlifecycle.server_gibt_es_nicht_siehe", "name", name)));
    }
    if (mgr.busy.contains(s.name)) {
      return CompletableFuture.failedFuture(
          new UserException(I18n.tr("serverlifecycle.wird_gerade_gestoppt_oder_geloescht", "name", s.name)));
    }
    return mgr.runPending(s.name, () -> start(s));
  }

  RegisteredServer start(ManagedServer s) {
    DockerClient docker = mgr.dockerOf(s);
    if (s.remote() && !mgr.nodeOnline(s)) {
      mgr.wake(mgr.nodeOf(s), m -> { });
    }
    Map<String, Object> info = docker.inspect(s.container());
    if (info == null) {
      throw new UserException(I18n.tr("serverlifecycle.container_fuer_fehlt_aufraeumen_mit", "name", s.name, "name2", s.name));
    }
    boolean running = Boolean.TRUE.equals(Json.obj(info.get("State")).get("Running"));
    if (!running) {
      mgr.creator.checkCapacity(s.name, s.ram, s.node);
      mgr.plugins.syncPacks(s, m -> { });
      if (mgr.containers.memoryModeOutdated(info)) {
        // Server von vor 0.17 (fester Heap) bzw. Einstellung geändert: Container mit neuem Speichermodell
        mgr.recreateContainer(s, () -> { });
        mgr.log.info(s.name + ": Container auf " + (mgr.cfg.dynamicHeap() ? "dynamischen" : "festen") + " Heap umgestellt");
      }
      docker.start(s.container());
      mgr.log.info("Server " + s.name + " gestartet");
    }
    s.running = true;
    mgr.emptySince.put(s.name, System.currentTimeMillis());
    if (s.registered == null) {
      mgr.register(s);
    }
    waitUntilReady(s);
    mgr.emptySince.put(s.name, System.currentTimeMillis());
    if (!running) {
      applyOps(s);
      applyDirectWhitelist(s);
      mgr.emit(I18n.shared(() -> I18n.tr("serverlifecycle.ist_online", "name", s.name)), null);
    }
    if (mgr.pregen.pregenActive(s.name)) {
      mgr.pregen.startPregen(s); // auch nach einem Neustart mitten im Vorgenerieren
    }
    return s.registered;
  }

  /** Gibt allen Admins aus MCNET_ADMINS OP (per RCON, bei jedem Start – ist idempotent). */
  private void applyOps(ManagedServer s) {
    if (!mgr.cfg.autoOp()) {
      return;
    }
    List<String> names = mgr.cfg.admins().stream().filter(a -> !a.equals("*")).sorted().toList();
    if (names.isEmpty()) {
      return;
    }
    String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
    if (password == null) {
      mgr.log.warn("Kein RCON-Passwort für " + s.name + " gefunden – Admins bekommen kein OP");
      return;
    }
    List<String> cmds = names.stream().map(n -> "op " + n).toList();
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        List<String> out = RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, cmds);
        mgr.log.info("OP auf " + s.name + ": " + String.join(" | ", out).strip());
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          mgr.log.warn("OP auf " + s.name + " fehlgeschlagen: " + e.getMessage());
        } else {
          ServerManager.sleep(2000); // RCON startet manchmal kurz nach dem Server-Ping
        }
      }
    }
  }

  /**
   * Direkt-Server sind nicht durch die Netzwerk-Whitelist geschützt (kein Velocity davor) – ist sie an,
   * wird sie beim Start per RCON übernommen (Whitelist-Namen + Admins).
   */
  private void applyDirectWhitelist(ManagedServer s) {
    NetworkState st = mgr.netState;
    if (!s.direct() || st == null || !st.whitelistOn()) {
      return;
    }
    Set<String> names = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    names.addAll(st.whitelistNames());
    mgr.cfg.admins().stream().filter(a -> !a.equals("*")).forEach(names::add);
    List<String> cmds = new ArrayList<>();
    for (String n : names) {
      if (n.matches("[A-Za-z0-9_.]{1,16}")) {
        cmds.add("whitelist add " + n);
      }
    }
    cmds.add("whitelist on");
    String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
    if (password == null) {
      return;
    }
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, cmds);
        mgr.log.info("Whitelist auf " + s.name + " übernommen (" + names.size() + " Namen)");
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          mgr.log.warn("Whitelist auf " + s.name + " fehlgeschlagen: " + e.getMessage());
        } else {
          ServerManager.sleep(2000);
        }
      }
    }
  }

  /** OP für einen Spieler auf einem laufenden dynamischen Server (per RCON). */
  public CompletableFuture<String> op(String server, String player) {
    ManagedServer s = mgr.require(server);
    return CompletableFuture.supplyAsync(() -> {
      if (!s.running) {
        throw new UserException(I18n.tr("serverlifecycle.laeuft_gerade_nicht_erst_starten", "name", s.name));
      }
      String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
      if (password == null) {
        throw new UserException(I18n.tr("serverlifecycle.kein_rcon_passwort_fuer_gefunden", "name", s.name));
      }
      try {
        return RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, List.of("op " + player)).get(0).strip();
      } catch (IOException e) {
        throw new UserException(I18n.tr("serverlifecycle.rcon_zu_fehlgeschlagen", "name", s.name, "message", e.getMessage()));
      }
    }, mgr.executor);
  }

  /** Fallback für ältere Server: itzg legt das Passwort in /data/.rcon-cli.env ab. */
  String readRconPasswordFile(ManagedServer s) {
    for (String file : List.of(".rcon-cli.env", ".rcon-cli.yaml")) {
      try {
        byte[] b = mgr.filesOf(s).read(s.name + "/" + file, 8192);
        if (b == null) {
          continue;
        }
        for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
          String l = line.strip();
          if (l.startsWith("password=") || l.startsWith("password:")) {
            String v = l.substring(9).strip();
            if (v.length() >= 2 && (v.startsWith("\"") || v.startsWith("'"))) {
              v = v.substring(1, v.length() - 1);
            }
            return v.isEmpty() ? null : v;
          }
        }
      } catch (IOException | RuntimeException ignored) {
        // Datei fehlt – nächste probieren
      }
    }
    return null;
  }

  static String randomHex(int bytes) {
    byte[] b = new byte[bytes];
    new java.security.SecureRandom().nextBytes(b);
    StringBuilder sb = new StringBuilder();
    for (byte x : b) {
      sb.append(String.format("%02x", x));
    }
    return sb.toString();
  }

  /** "Paper 1.21.4" / "1.21.4" / "26.3" → Versionsnummer oder null. */
  public static String parseMcVersion(String pingName) {
    if (pingName == null) {
      return null;
    }
    java.util.regex.Matcher m = ServerManager.MC_VERSION.matcher(pingName);
    return m.find() ? m.group(1) : null;
  }

  /** Merkt sich die echte Minecraft-Version aus einem Ping (für "LATEST"). */
  void noteVersion(ManagedServer s, ServerPing ping) {
    try {
      if (ping != null && ping.getVersion() != null && ping.getVersion().getProtocol() > 0) {
        s.protocol = ping.getVersion().getProtocol();
      }
      String v = ping == null || ping.getVersion() == null ? null : parseMcVersion(ping.getVersion().getName());
      if (v != null && !v.equals(s.mcVersion)) {
        s.mcVersion = v;
        NetworkState ns = mgr.netState;
        if (ns != null) {
          ns.setMcVersion(s.name, v);
        }
      }
    } catch (RuntimeException e) {
      // Ping ohne Versionsangabe – egal
    }
  }

  /** Version per Ping nachholen (z. B. für Server, die schon liefen, als mcnet startete). */
  public boolean refreshVersion(ManagedServer s) {
    RegisteredServer r = s.registered;
    if (r == null || !s.running) {
      return false;
    }
    try {
      noteVersion(s, r.ping().get(3, TimeUnit.SECONDS));
    } catch (ExecutionException | TimeoutException | RuntimeException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    return s.mcVersion != null;
  }

  private void waitUntilReady(ManagedServer s) {
    int timeout = s.type.isModded()
        ? Math.max(mgr.cfg.startTimeoutSeconds(), 1800) : mgr.cfg.startTimeoutSeconds();
    long deadline = System.currentTimeMillis() + timeout * 1000L;
    while (System.currentTimeMillis() < deadline) {
      try {
        noteVersion(s, s.registered.ping().get(4, TimeUnit.SECONDS));
        return; // antwortet auf Server-List-Ping → bereit
      } catch (ExecutionException | TimeoutException e) {
        // noch nicht bereit
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException(I18n.tr("serverlifecycle.start_abgebrochen"));
      }
      Map<String, Object> info = mgr.dockerOf(s).inspect(s.container());
      Map<String, Object> state = Json.obj(info == null ? null : info.get("State"));
      if (!Boolean.TRUE.equals(state.get("Running"))) {
        s.running = false;
        Object exit = state.getOrDefault("ExitCode", "?");
        boolean oom = Boolean.TRUE.equals(state.get("OOMKilled"));
        String why = oom ? I18n.tr("serverlifecycle.zu_wenig_ram_mehr_ram") : I18n.tr("serverlifecycle.exit_code", "exit", exit);
        mgr.crashEvent(s.name, I18n.shared(() -> I18n.tr("serverlifecycle.ist_beim_start_abgestuerzt", "name", s.name, "why", why)), mgr.tailLogs(s));
        throw new UserException(I18n.tr("serverlifecycle.ist_beim_start_abgestuerzt_details", "name", s.name, "why", why, "name2", s.name));
      }
      ServerManager.sleep(3000);
    }
    throw new UserException(I18n.tr("serverlifecycle.ist_nach_s_noch_nicht", "name", s.name, "timeout", timeout, "name2", s.name));
  }

  public CompletableFuture<Void> stop(String name, String reason) {
    ManagedServer s = mgr.require(name);
    return mgr.runBusy(s.name, () -> {
      moveToLobby(s, () -> I18n.tr("serverlifecycle.wird_gestoppt", "name", s.name, "reason", reason));
      mgr.dockerOf(s).stop(s.container(), 60);
      s.running = false;
      mgr.emptySince.remove(s.name);
      mgr.log.info("Server " + s.name + " gestoppt (" + reason + ")");
      mgr.emit(I18n.shared(() -> reason.contains("leer") ? I18n.tr("serverlifecycle.schlaeft", "name", s.name, "reason", reason)
          : I18n.tr("serverlifecycle.wurde_gestoppt", "name", s.name, "md", DiscordBot.md(reason))), null);
    });
  }

  public CompletableFuture<Void> delete(String name) {
    ManagedServer s = mgr.require(name);
    return mgr.runBusy(s.name, () -> {
      moveToLobby(s, () -> I18n.tr("serverlifecycle.wird_geloescht", "name", s.name));
      DockerClient docker = mgr.dockerOf(s);
      docker.stop(s.container(), 30);
      docker.remove(s.container());
      mgr.unregister(s);
      mgr.servers.remove(s.name);
      if (mgr.netState != null) {
        mgr.netState.forgetServer(s.name);
      }
      mgr.emptySince.remove(s.name);
      try {
        mgr.filesOf(s).delete(s.name);
      } catch (IOException e) {
        throw new UserException(I18n.tr("serverlifecycle.container_geloescht_aber_ordner_nicht", "message", e.getMessage()));
      }
      ModpackCreator mp = mgr.modpacks;
      if (mp != null) {
        mp.forget(s.name);
      }
      GameStats gs = mgr.gameStats;
      if (gs != null) {
        gs.forget(s.name);
      }
      mgr.log.info("Server " + s.name + " gelöscht");
      mgr.emit(I18n.shared(() -> I18n.tr("serverlifecycle.wurde_geloescht", "name", s.name)), null);
    });
  }

  private void moveToLobby(ManagedServer s, java.util.function.Supplier<String> message) {
    if (s.registered == null) {
      return;
    }
    Optional<RegisteredServer> lobby = mgr.proxy.getServer(mgr.cfg.lobbyServer());
    boolean any = false;
    for (Player p : s.registered.getPlayersConnected()) {
      any = true;
      Languages.run(p, () -> p.sendRichMessage(Msg.info(Msg.esc(message.get()))));
      lobby.ifPresent(l -> p.createConnectionRequest(l).fireAndForget());
    }
    if (any) {
      ServerManager.sleep(2000);
    }
  }

  public CompletableFuture<String> logs(String name, int lines) {
    ManagedServer s = mgr.require(name);
    return CompletableFuture.supplyAsync(() -> mgr.dockerOf(s).logs(s.container(), lines), mgr.executor);
  }
}
