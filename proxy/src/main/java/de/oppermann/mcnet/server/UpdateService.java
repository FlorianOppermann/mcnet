package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Updates: prüft regelmäßig auf neue Versionen (Paper, Purpur, Minecraft, Modpacks) und spielt sie auf Wunsch ein. */
public final class UpdateService {

  private final ServerManager mgr;

  private final Map<String, UpdateChecker.Update> updates = new ConcurrentHashMap<>();

  private volatile String cfApiKey;

  UpdateService(ServerManager mgr) {
    this.mgr = mgr;
  }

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
        progress.accept(I18n.tr("updateservice.modpack_version_wird_festgehalten", "value", (v.label() == null ? v.id() : v.label())));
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
          var found = u;
          mgr.emit(I18n.shared(() -> I18n.tr("updateservice.update_fuer_im_dashboard_oder", "name", s.name, "md", DiscordBot.md(found.from()), "md2", DiscordBot.md(found.to()), "name2", s.name)), null);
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
      throw new UserException(I18n.tr("updateservice.fuer_ist_kein_update_bekannt", "name", s.name));
    }
    boolean wasRunning = s.running;
    CompletableFuture<Void> stopped = wasRunning ? mgr.lifecycle().stop(s.name, I18n.tr("updateservice.update_auf", "to", u.to())) : CompletableFuture.completedFuture(null);
    return stopped.thenCompose(v -> mgr.runBusy(s.name, () -> {
      progress.accept(I18n.tr("updateservice.aktualisiere", "name", s.name, "from", u.from(), "to", u.to()));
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
      mgr.emit(I18n.shared(() -> I18n.tr("updateservice.aktualisiert", "name", s.name, "md", DiscordBot.md(u.from()), "md2", DiscordBot.md(u.to()))), null);
    })).thenCompose(v -> wasRunning ? mgr.lifecycle().ensureRunning(s.name).thenApply(x -> (Void) null)
        : CompletableFuture.completedFuture(null));
  }
}
