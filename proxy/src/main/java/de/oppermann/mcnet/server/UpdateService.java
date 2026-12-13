package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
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

/** Updates: prüft regelmäßig auf neue Versionen (Paper, Purpur, Minecraft, Modpacks) und spielt sie auf Wunsch ein. */
public final class UpdateService {

  private final ServerManager mgr;

  UpdateService(ServerManager mgr) {
    this.mgr = mgr;
  }

  private final Map<String, UpdateChecker.Update> updates = new ConcurrentHashMap<>();

  private volatile String cfApiKey;

  public void setCurseForgeKey(String key) {
    this.cfApiKey = key == null || key.isBlank() ? null : key.trim();
  }

  public UpdateChecker.Update updateFor(String name) {
    return updates.get(name);
  }

  /** Neueste Modpack-Version festhalten, damit sie sich nicht von selbst aktualisiert. */
  void pinPack(ManagedServer s, Consumer<String> progress) {
    try {
      UpdateChecker.PackVersion v = UpdateChecker.fetchPack(ModpackInstaller.parse(s.pack), cfApiKey);
      if (v != null && v.id() != null) {
        s.options.put("packversion", v.id());
        if (v.label() != null) {
          s.options.put("packlabel", v.label().length() > 60 ? v.label().substring(0, 60) : v.label());
        }
        progress.accept("Modpack-Version " + (v.label() == null ? v.id() : v.label()) + " wird festgehalten.");
      }
    } catch (IOException | RuntimeException e) {
      mgr.log.info(s.name + ": Pack-Version nicht ermittelbar (" + e.getMessage() + ") – aktualisiert sich selbst");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Alle Server auf neuere Versionen prüfen (Paper/Purpur/Fabric mit fester Version, Modpacks). */
  public void checkUpdates() {
    Map<ServerType, String> latest = new java.util.EnumMap<>(ServerType.class);
    for (ManagedServer s : List.copyOf(mgr.servers.values())) {
      try {
        UpdateChecker.Update u = null;
        if (s.type == ServerType.MODPACK) {
          String pinned = s.options.get("packversion");
          if (pinned != null) {
            UpdateChecker.PackVersion v = UpdateChecker.fetchPack(ModpackInstaller.parse(s.pack), cfApiKey);
            if (v != null && v.id() != null && !v.id().equals(pinned)) {
              u = new UpdateChecker.Update("pack", s.options.getOrDefault("packlabel", pinned), v.label(), v.id());
            }
          }
        } else if ((s.type == ServerType.PAPER || s.type == ServerType.PURPUR || s.type == ServerType.FABRIC)
            && UpdateChecker.RELEASE.matcher(s.version).matches()) {
          String l = latest.get(s.type);
          if (l == null && !latest.containsKey(s.type)) {
            l = UpdateChecker.fetchLatest(s.type);
            latest.put(s.type, l);
          }
          if (l != null && UpdateChecker.compare(l, s.version) > 0) {
            u = new UpdateChecker.Update("version", s.version, l, l);
          }
        }
        if (u == null) {
          updates.remove(s.name);
          continue;
        }
        updates.put(s.name, u);
        if (mgr.netState != null && !u.toId().equals(mgr.netState.updateNotified(s.name))) {
          mgr.netState.setUpdateNotified(s.name, u.toId());
          mgr.emit("⬆️ Update für **" + s.name + "**: " + DiscordBot.md(u.from()) + " → " + DiscordBot.md(u.to())
              + " – im Dashboard oder mit /mc update " + s.name, null);
        }
      } catch (IOException | RuntimeException e) {
        mgr.log.debug("Update-Prüfung " + s.name + ": " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  /** Bekanntes Update einspielen: kurz stoppen, Container neu, wieder starten. */
  public CompletableFuture<Void> applyUpdate(String name, Consumer<String> progress) {
    ManagedServer s = mgr.require(name);
    UpdateChecker.Update u = updates.get(s.name);
    if (u == null) {
      throw new UserException("Für '" + s.name + "' ist kein Update bekannt. /mc updates prüft neu.");
    }
    boolean wasRunning = s.running;
    CompletableFuture<Void> stopped = wasRunning ? mgr.stop(s.name, "Update auf " + u.to()) : CompletableFuture.completedFuture(null);
    return stopped.thenCompose(v -> mgr.runBusy(s.name, () -> {
      progress.accept("Aktualisiere " + s.name + ": " + u.from() + " → " + u.to() + " …");
      DockerClient docker = mgr.dockerOf(s);
      if (u.kind().equals("version")) {
        s.version = u.toId();
      } else {
        s.options.put("packversion", u.toId());
        s.options.put("packlabel", u.to() == null ? u.toId() : u.to());
      }
      String image = mgr.containers().imageFor(s);
      docker.remove(s.container());
      docker.create(s.container(), mgr.containers().buildSpec(s, image, s.options), image);
      updates.remove(s.name);
      mgr.emit("⬆️ **" + s.name + "** aktualisiert: " + DiscordBot.md(u.from()) + " → " + DiscordBot.md(u.to()), null);
    })).thenCompose(v -> wasRunning ? mgr.ensureRunning(s.name).thenApply(x -> (Void) null)
        : CompletableFuture.completedFuture(null));
  }
}
