package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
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

/** Plugins und Mods eines Servers: auf Modrinth suchen, installieren, entfernen und die Plugin-Pakete abgleichen. */
public final class PluginOperations {

  private final ServerManager mgr;

  PluginOperations(ServerManager mgr) {
    this.mgr = mgr;
  }

  /**
   * Plugin-Pakete abgleichen (beim Start und nach dem Umschalten). Fehler stoppen den Start nicht –
   * dann läuft der Server eben mit dem bisherigen Stand.
   */
  public PluginPacks.Report syncPacks(ManagedServer s, Consumer<String> progress) {
    PluginPacks pk = mgr.packs;
    NetworkState ns = mgr.netState;
    if (pk == null || ns == null) {
      return null;
    }
    java.util.Set<String> enabled = ns.serverPacks(s.name);
    Map<String, String> installed = ns.packFiles(s.name);
    if (enabled.isEmpty() && installed.isEmpty()) {
      return null;
    }
    try {
      ServerFiles fs = mgr.filesOf(s);
      String gv = s.mcVersion;
      if (gv == null) {
        try {
          gv = PluginBrowser.gameVersion(s, fs);
        } catch (UserException e) {
          if (!"plugin".equals(PluginPacks.platform(s))) {
            throw e;
          }
        }
      }
      PluginPacks.Report r = pk.sync(s, fs, enabled, installed, gv, progress);
      ns.setPackFiles(s.name, installed);
      if (r.changed() || !r.skipped().isEmpty()) {
        mgr.log.info(s.name + ": Pakete – " + r.text());
      }
      return r;
    } catch (IOException | RuntimeException e) {
      mgr.log.warn(s.name + ": Pakete nicht abgeglichen: " + e.getMessage());
      progress.accept("Pakete nicht abgeglichen: " + e.getMessage());
      return null;
    }
  }

  /** Paket für einen Server an- oder ausschalten und sofort abgleichen (wirkt nach dem nächsten Start). */
  public CompletableFuture<PluginPacks.Report> setPack(String name, String packId, boolean on, Consumer<String> progress) {
    ManagedServer s = mgr.require(name);
    PluginPacks pk = mgr.packs;
    if (pk == null || pk.get(packId) == null) {
      throw new UserException("Unbekanntes Paket '" + packId + "'. Vorhanden: /mc packs");
    }
    if (on && PluginPacks.platform(s) == null) {
      throw new UserException(s.name + " (" + s.options.getOrDefault("jarsoftware", s.type.id())
          + ") kann keine Plugins oder Mods laden.");
    }
    java.util.Set<String> set = mgr.netState.serverPacks(s.name);
    if (on ? !set.add(packId) : !set.remove(packId)) {
      throw new UserException("Paket ist auf " + s.name + " schon " + (on ? "an." : "aus."));
    }
    mgr.netState.setServerPacks(s.name, set);
    return mgr.busyCall(s.name, () -> {
      PluginPacks.Report r = syncPacks(s, progress);
      return r == null ? new PluginPacks.Report(List.of(), List.of(), List.of(), List.of()) : r;
    });
  }

  public CompletableFuture<List<PluginBrowser.Hit>> pluginSearch(String name, String query) {
    ManagedServer s = mgr.require(name);
    return CompletableFuture.supplyAsync(() -> {
      try {
        return PluginBrowser.search(query, s, PluginBrowser.gameVersion(s, mgr.filesOf(s)));
      } catch (IOException e) {
        throw new UserException("Suche fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
    }, mgr.executor);
  }

  public CompletableFuture<String> pluginInstall(String name, String slug) {
    ManagedServer s = mgr.require(name);
    if (!slug.matches("[A-Za-z0-9_\\-]{1,64}")) {
      throw new UserException("Ungültiger Projektname.");
    }
    return CompletableFuture.supplyAsync(() -> {
      Path stage = null;
      try {
        String version = PluginBrowser.gameVersion(s, mgr.filesOf(s));
        stage = mgr.worlds.stage(s);
        String file = ModpackInstaller.downloadMod(slug, PluginBrowser.loaders(s), version,
            stage.resolve(PluginBrowser.folder(s)));
        mgr.worlds.commit(s, stage);
        stage = null;
        return file;
      } catch (IOException e) {
        throw new UserException("Installation fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      } finally {
        if (stage != null) {
          mgr.worlds.discard(s, stage);
        }
      }
    }, mgr.executor);
  }

  public List<String> installedPlugins(String name) {
    ManagedServer s = mgr.require(name);
    try {
      return PluginBrowser.installed(mgr.filesOf(s), s);
    } catch (IOException e) {
      throw new UserException("Liste nicht lesbar: " + e.getMessage());
    }
  }

  public boolean removePlugin(String name, String file) {
    ManagedServer s = mgr.require(name);
    try {
      return PluginBrowser.remove(mgr.filesOf(s), s, file);
    } catch (IOException e) {
      throw new UserException("Entfernen fehlgeschlagen: " + e.getMessage());
    }
  }
}
