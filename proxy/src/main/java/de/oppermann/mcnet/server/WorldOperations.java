package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.util.FileUtils;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Welt-Operationen auf gestoppten Servern: zurücksetzen, Karte ersetzen, Welt-Zip einspielen, als Vorlage sichern. */
public final class WorldOperations {

  private final ServerManager mgr;

  WorldOperations(ServerManager mgr) {
    this.mgr = mgr;
  }

  ManagedServer requireStopped(String name) {
    ManagedServer s = mgr.require(name);
    if (s.running || mgr.isPending(s.name) || mgr.busy.contains(s.name)) {
      throw new UserException(I18n.tr("worldoperations.muss_dafuer_gestoppt_sein_mc", "name", s.name, "name2", s.name));
    }
    return s;
  }

  /** Arbeitsordner für Dateioperationen: lokal der Server-Ordner, sonst ein Zwischenordner. */
  Path stage(ManagedServer s) throws IOException {
    return s.remote() ? Files.createTempDirectory("mcnet-stage-") : mgr.cfg.serversDir().resolve(s.name);
  }

  /** Zwischenordner zum Knoten übertragen und aufräumen (lokal: nichts zu tun). */
  void commit(ManagedServer s, Path stage) throws IOException {
    if (s.remote()) {
      try {
        mgr.filesOf(s).push(stage, s.name);
      } finally {
        ServerManager.deleteRecursively(stage);
      }
    }
  }

  void discard(ManagedServer s, Path stage) {
    if (s.remote()) {
      try {
        ServerManager.deleteRecursively(stage);
      } catch (IOException ignored) {
        // egal
      }
    }
  }

  /** Vorhandene Welten nach world.old-&lt;zeit&gt; schieben (für entfernte Knoten). */
  private void moveWorldsAside(ManagedServer s) throws IOException {
    ServerFiles fs = mgr.filesOf(s);
    long ts = System.currentTimeMillis() / 1000;
    for (ServerFiles.FileInfo f : fs.list(s.name)) {
      if (f.dir() && (f.name().equals("world") || f.name().equals("world_nether")
          || f.name().equals("world_the_end"))) {
        fs.move(s.name + "/" + f.name(), s.name + "/" + f.name() + ".old-" + ts);
      }
    }
  }

  /** Welt neu: Map/Vorlage erneut einsetzen oder ganz neu generieren lassen. */
  public CompletableFuture<Void> reset(String name, Consumer<String> progress) {
    ManagedServer s = requireStopped(name);
    return mgr.runBusy(s.name, () -> {
      ServerFiles fs = mgr.filesOf(s);
      Path stage = null;
      try {
        for (ServerFiles.FileInfo f : fs.list(s.name)) {
          if (f.dir() && (FileUtils.isWorldDir(f.name()) || f.name().startsWith("world.old-"))) {
            fs.delete(s.name + "/" + f.name());
          }
        }
        String map = s.options.get("map");
        String tpl = s.options.get("template");
        Templates t = mgr.templates;
        if (map != null) {
          stage = stage(s);
          MapInstaller.install(map, stage, progress);
          commit(s, stage);
        } else if (tpl != null && t != null && t.get(tpl) != null && t.get(tpl).withWorld()) {
          progress.accept(I18n.tr("worldoperations.setze_welt_aus_vorlage", "tpl", tpl));
          stage = stage(s);
          FileUtils.copyTree(t.filesDir(tpl), stage, rel -> {
            String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
            return FileUtils.isWorldDir(top);
          });
          commit(s, stage);
        } else {
          progress.accept(I18n.tr("worldoperations.welt_geloescht_beim_naechsten_start", "value", (s.options.containsKey("seed") ? I18n.tr("worldoperations.gleicher_seed") : ".")));
        }
      } catch (IOException e) {
        if (stage != null) {
          discard(s, stage);
        }
        throw new UserException(I18n.tr("worldoperations.zuruecksetzen_fehlgeschlagen", "message", e.getMessage()));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
      mgr.emit(I18n.shared(() -> I18n.tr("worldoperations.welt_von_wurde_zurueckgesetzt", "name", s.name)), null);
    });
  }

  /** Neue Map für einen bestehenden (gestoppten) Server; merkt sie sich fürs Zurücksetzen. */
  public CompletableFuture<Void> replaceMap(String name, String url, Consumer<String> progress) {
    ManagedServer s = requireStopped(name);
    String u = MapInstaller.check(url);
    return mgr.runBusy(s.name, () -> {
      Path stage = null;
      try {
        if (s.remote()) {
          moveWorldsAside(s);
        }
        stage = stage(s);
        MapInstaller.install(u, stage, progress);
        commit(s, stage);
        stage = null;
        mgr.recreateContainer(s, () -> s.options.put("map", u));
      } catch (IOException e) {
        throw new UserException(I18n.tr("worldoperations.map_wechsel_fehlgeschlagen", "message", e.getMessage()));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
    });
  }

  /** Lädt eine hochgeladene Welt-Zip in einen gestoppten Server (alte Welt → world.old-*). */
  public CompletableFuture<Void> installWorldZip(String name, Path zip) {
    ManagedServer s = requireStopped(name);
    return mgr.runBusy(s.name, () -> {
      Path stage = null;
      try {
        if (s.remote()) {
          moveWorldsAside(s);
        }
        stage = stage(s);
        MapInstaller.extractWorld(zip, stage);
        commit(s, stage);
        stage = null;
        if (s.options.containsKey("map")) {
          mgr.recreateContainer(s, () -> s.options.remove("map"));
        }
      } catch (IOException e) {
        throw new UserException(I18n.tr("worldoperations.welt_upload_fehlgeschlagen", "message", e.getMessage()));
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
      mgr.emit(I18n.shared(() -> I18n.tr("worldoperations.hat_neue_welt_bekommen", "name", s.name)), null);
    });
  }

  /** Dateien eines Servers in eine Vorlage übernehmen. */
  public CompletableFuture<Void> snapshotTemplate(String server, String template, boolean withWorld) {
    ManagedServer s = mgr.require(server);
    Templates t = mgr.templates;
    if (t == null) {
      throw new UserException(I18n.tr("worldoperations.vorlagen_sind_nicht_verfuegbar"));
    }
    return CompletableFuture.runAsync(() -> {
      try {
        t.snapshot(mgr.filesOf(s), s.name, template, withWorld);
      } catch (IOException e) {
        throw new UserException(I18n.tr("worldoperations.speichern_fehlgeschlagen", "message", e.getMessage()));
      }
    }, mgr.executor);
  }
}
