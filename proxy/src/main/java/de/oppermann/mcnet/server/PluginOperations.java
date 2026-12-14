package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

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
      progress.accept(I18n.tr("pluginoperations.pakete_nicht_abgeglichen", "message", e.getMessage()));
      return null;
    }
  }

  /** Paket für einen Server an- oder ausschalten und sofort abgleichen (wirkt nach dem nächsten Start). */
  public CompletableFuture<PluginPacks.Report> setPack(String name, String packId, boolean on, Consumer<String> progress) {
    ManagedServer s = mgr.require(name);
    PluginPacks pk = mgr.packs;
    if (pk == null || pk.get(packId) == null) {
      throw new UserException(I18n.tr("pluginoperations.unbekanntes_paket_vorhanden_mc_packs", "packId", packId));
    }
    if (on && PluginPacks.platform(s) == null) {
      throw new UserException(I18n.tr("pluginoperations.kann_keine_plugins_oder_mods", "name", s.name, "orDefault", s.options.getOrDefault("jarsoftware", s.type.id())));
    }
    java.util.Set<String> set = mgr.netState.serverPacks(s.name);
    if (on ? !set.add(packId) : !set.remove(packId)) {
      throw new UserException(I18n.tr("pluginoperations.paket_ist_auf_schon", "name", s.name, "value", (on ? I18n.tr("common.on") : I18n.tr("common.off")) + "."));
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
        throw new UserException(I18n.tr("pluginoperations.suche_fehlgeschlagen", "message", e.getMessage()));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
    }, mgr.executor);
  }

  public CompletableFuture<String> pluginInstall(String name, String slug) {
    ManagedServer s = mgr.require(name);
    if (!slug.matches("[A-Za-z0-9_\\-]{1,64}")) {
      throw new UserException(I18n.tr("pluginoperations.ungueltiger_projektname"));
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
        throw new UserException(I18n.tr("pluginoperations.installation_fehlgeschlagen", "message", e.getMessage()));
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
      throw new UserException(I18n.tr("pluginoperations.liste_nicht_lesbar", "message", e.getMessage()));
    }
  }

  public boolean removePlugin(String name, String file) {
    ManagedServer s = mgr.require(name);
    try {
      return PluginBrowser.remove(mgr.filesOf(s), s, file);
    } catch (IOException e) {
      throw new UserException(I18n.tr("pluginoperations.entfernen_fehlgeschlagen", "message", e.getMessage()));
    }
  }
}
