package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.FileUtils;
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

/** Chunk-Vorgenerierung mit Chunky: installieren, starten, Fortschritt verfolgen, Server bis zum Ende sperren. */
public final class PregenService {

  private final ServerManager mgr;

  PregenService(ServerManager mgr) {
    this.mgr = mgr;
  }

  static final Pattern CHUNKY_PROGRESS = Pattern.compile(
      "Task (running|finished) for \\S+? Processed: (\\d+) chunks \\(([\\d.,]+)%\\)(?:, ETA: ([\\d:]+))?");

  private final Map<String, Set<java.util.UUID>> pregenWaiters = new ConcurrentHashMap<>();

  private final Map<String, Integer> pregenRetries = new ConcurrentHashMap<>();

  public NetworkState.Pregen pregenOf(String name) {
    NetworkState st = mgr.netState;
    return st == null ? null : st.pregen(name);
  }

  /** Läuft für den Server eine Vorgenerierung (dann ist er gesperrt)? */
  public boolean pregenActive(String name) {
    return pregenOf(name) != null;
  }

  /** "42,0 %, noch ca. 0:05:10" bzw. null. */
  public String pregenText(String name) {
    NetworkState.Pregen p = pregenOf(name);
    if (p == null) {
      return null;
    }
    if (!p.started()) {
      return "startet gleich (Radius " + p.radius() + ")";
    }
    return String.format(Locale.GERMANY, "%.1f %%", p.percent())
        + (p.eta() != null ? ", noch ca. " + p.eta() : "") + " (Radius " + p.radius() + ")";
  }

  /** Für Tests ersetzbar: Mod/Plugin von Modrinth laden (gameVersion null = neueste). */
  public interface ModDownload {
    String get(String slug, List<String> loaders, String gameVersion, Path dir) throws IOException, InterruptedException;
  }

  public volatile ModDownload modDownload = ModpackInstaller::downloadMod;

  /** Chunky für Server, bei denen es nicht über MODRINTH_PROJECTS kommt (Mod-Server, eigene Jars). */
  void installChunky(ManagedServer s, Path dir, Consumer<String> progress) throws IOException {
    if (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC) {
      return; // kommt per MODRINTH_PROJECTS (optional)
    }
    if (s.direct()) {
      throw new UserException("Vorgenerieren geht nicht bei " + s.options.getOrDefault("jarsoftware", "dieser Jar")
          + " (Direktverbindung) – Chunky braucht Paper, Fabric oder Forge.");
    }
    boolean plugins = s.paperLike();
    boolean concrete = MinecraftVersions.parse(s.version) != null && !"LATEST".equalsIgnoreCase(s.version);
    if (!concrete && !plugins) {
      throw new UserException("Zum Vorgenerieren bitte die Minecraft-Version angeben (z. B. 1.21.4).");
    }
    Path target = dir.resolve(plugins ? "plugins" : "mods");
    try (Stream<Path> l = Files.isDirectory(target) ? Files.list(target) : Stream.empty()) {
      if (l.anyMatch(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("chunky"))) {
        return; // schon da (z. B. im Modpack)
      }
    }
    List<String> loaders = plugins ? List.of("paper", "spigot", "bukkit")
        : List.of(s.loader != null ? s.loader : "neoforge");
    progress.accept("Lade Chunky (Vorgenerierung) für " + String.join("/", loaders) + " " + s.version + " …");
    try {
      String file;
      try {
        file = modDownload.get("chunky", loaders, concrete ? s.version : null, target);
      } catch (UserException noRelease) {
        if (!plugins) {
          // Mods müssen zur Version passen – ohne Chunky wird eben nicht vorgeneriert
          progress.accept("Chunky gibt es für " + s.version + " noch nicht – der Server wird ohne Vorgenerierung erstellt.");
          s.options.remove("pregen");
          s.options.remove("border");
          return;
        }
        // Plugins laufen meist auch auf neueren Versionen (z. B. Paper-Experimental-Builds)
        progress.accept("Chunky ist für " + s.version + " noch nicht freigegeben – nehme die neueste Plugin-Version.");
        file = modDownload.get("chunky", loaders, null, target);
      }
      mgr.log.info(s.name + ": " + file + " installiert");
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw new UserException("Abgebrochen");
    }
  }

  /** Spieler wartet in der Lobby, bis die Vorgenerierung fertig ist. */
  void waitForPregen(Player p, ManagedServer s) {
    pregenWaiters.computeIfAbsent(s.name, k -> ConcurrentHashMap.newKeySet()).add(p.getUniqueId());
    p.sendRichMessage(Msg.info("<aqua>" + s.name + "</aqua> generiert gerade die Welt vor – "
        + Msg.esc(String.valueOf(pregenText(s.name))) + ". Du wirst automatisch verbunden, sobald es fertig ist."));
  }

  /** Chunky starten (beim ersten Start mit Weltgrenze; nach Neustarts geht es weiter). */
  void startPregen(ManagedServer s) {
    NetworkState.Pregen p = pregenOf(s.name);
    if (p == null) {
      return;
    }
    List<String> cmds = new ArrayList<>();
    if (p.border() && !p.started()) {
      cmds.add("worldborder center 0 0");
      cmds.add("worldborder set " + (2 * p.radius()));
    }
    // Chunky überspringt schon generierte Chunks – "start" + "confirm" setzt eine alte Aufgabe fort
    cmds.addAll(List.of("chunky center 0 0", "chunky radius " + p.radius(), "chunky start", "chunky confirm"));
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        mgr.rcon(s, cmds);
        boolean first = !p.started();
        mgr.netState.setPregen(s.name, new NetworkState.Pregen(p.radius(), p.border(), true, p.percent(), p.eta()));
        mgr.log.info(s.name + ": Vorgenerierung gestartet (Radius " + p.radius() + ")");
        if (first) {
          mgr.emit("⛏️ **" + s.name + "**: Welt wird vorgeneriert (Radius " + p.radius() + " Blöcke)", null);
        }
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          mgr.log.warn(s.name + ": Vorgenerierung ließ sich nicht starten: " + e.getMessage());
        } else {
          ServerManager.sleep(2000);
        }
      }
    }
  }

  /** Alle 30 s: Fortschritt holen (RCON, sonst Konsolen-Log), fertig → Server freigeben. */
  public void pregenTick() {
    NetworkState st = mgr.netState;
    if (st == null) {
      return;
    }
    for (ManagedServer s : List.copyOf(mgr.servers.values())) {
      NetworkState.Pregen p = st.pregen(s.name);
      if (p == null || !s.running || mgr.isPending(s.name) || mgr.busy.contains(s.name) || s.registered == null) {
        continue;
      }
      if (!p.started()) {
        startPregen(s);
        continue;
      }
      String out;
      try {
        List<String> o = mgr.rcon(s, List.of("chunky progress"));
        out = o.isEmpty() ? "" : o.get(0).replaceAll("§.", "");
      } catch (IOException e) {
        continue;
      }
      java.util.regex.Matcher m = CHUNKY_PROGRESS.matcher(out);
      boolean fromRcon = m.find();
      String[] last = fromRcon ? new String[] {m.group(1), m.group(3), m.group(4)} : null;
      if (!fromRcon) {
        try { // Chunky antwortet manchmal nur in die Konsole
          java.util.regex.Matcher lm = CHUNKY_PROGRESS.matcher(mgr.dockerOf(s).logs(s.container(), 400).replaceAll("§.", ""));
          while (lm.find()) {
            last = new String[] {lm.group(1), lm.group(3), lm.group(4)};
          }
        } catch (RuntimeException e) {
          // ohne Log bleibt der alte Stand
        }
      }
      String lower = out.toLowerCase(Locale.ROOT);
      // "unknown command": Chunky fehlt – nach ein paar Versuchen gibt mcnet den Server frei
      boolean noTask = lower.contains("no tasks") || lower.contains("keine aufgabe")
          || (last == null && lower.contains("unknown"));
      double pct = p.percent();
      String eta = p.eta();
      boolean finished = false;
      if (last != null) {
        try {
          pct = Double.parseDouble(last[1].replace(',', '.'));
        } catch (NumberFormatException ignored) {
          // alter Wert
        }
        eta = last[2];
        finished = last[0].equals("finished") || pct >= 100;
      }
      if (finished) {
        finishPregen(s, true);
        continue;
      }
      if (noTask) {
        // läuft nicht (mehr), ist aber nicht fertig – neu anstoßen, höchstens ein paar Mal
        int tries = pregenRetries.merge(s.name, 1, Integer::sum);
        if (tries > 4) {
          mgr.log.warn(s.name + ": Chunky läuft nicht – Vorgenerierung abgebrochen");
          finishPregen(s, false);
        } else {
          startPregen(s);
        }
        continue;
      }
      if (fromRcon) {
        pregenRetries.remove(s.name);
      }
      st.setPregen(s.name, new NetworkState.Pregen(p.radius(), p.border(), true, pct, eta));
    }
  }

  /** Vorgenerierung beenden: Server freigeben und wartende Spieler verbinden. */
  void finishPregen(ManagedServer s, boolean done) {
    NetworkState.Pregen p = pregenOf(s.name);
    if (p == null) {
      return;
    }
    mgr.netState.setPregen(s.name, null);
    pregenRetries.remove(s.name);
    mgr.emptySince.put(s.name, System.currentTimeMillis());
    mgr.emit(done ? "✅ **" + s.name + "**: Welt vorgeneriert (Radius " + p.radius() + ") – der Server ist offen"
        : "⚠️ **" + s.name + "**: Vorgenerierung abgebrochen – der Server ist offen", null);
    Set<java.util.UUID> waiting = pregenWaiters.remove(s.name);
    if (waiting == null || mgr.proxy == null) {
      return;
    }
    for (java.util.UUID id : waiting) {
      mgr.proxy.getPlayer(id).ifPresent(pl -> {
        if (pl.isActive() && s.registered != null) {
          pl.sendRichMessage(Msg.ok("<aqua>" + s.name + "</aqua> ist fertig vorgeneriert – verbinde …"));
          pl.createConnectionRequest(s.registered).fireAndForget();
        }
      });
    }
  }

  /** /mc pregen &lt;name&gt; stop: Chunky abbrechen und den Server freigeben. */
  public CompletableFuture<Void> cancelPregen(String name) {
    ManagedServer s = mgr.require(name);
    if (!pregenActive(s.name)) {
      throw new UserException("Auf '" + s.name + "' läuft keine Vorgenerierung.");
    }
    return CompletableFuture.runAsync(() -> {
      if (s.running) {
        try {
          mgr.rcon(s, List.of("chunky cancel", "chunky confirm"));
        } catch (IOException e) {
          mgr.log.warn(s.name + ": chunky cancel fehlgeschlagen: " + e.getMessage());
        }
      }
      finishPregen(s, false);
    }, mgr.executor);
  }
}
