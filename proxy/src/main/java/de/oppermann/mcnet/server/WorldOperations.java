package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.util.FileUtils;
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

/** Welt-Operationen auf gestoppten Servern: zurücksetzen, Karte ersetzen, Welt-Zip einspielen, als Vorlage sichern. */
public final class WorldOperations {

  private final ServerManager mgr;

  WorldOperations(ServerManager mgr) {
    this.mgr = mgr;
  }

  ManagedServer requireStopped(String name) {
    ManagedServer s = mgr.require(name);
    if (s.running || mgr.isPending(s.name) || mgr.busy.contains(s.name)) {
      throw new UserException("'" + s.name + "' muss dafür gestoppt sein: /mc stop " + s.name);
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
          progress.accept("Setze Welt aus Vorlage " + tpl + " ein …");
          stage = stage(s);
          FileUtils.copyTree(t.filesDir(tpl), stage, rel -> {
            String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
            return FileUtils.isWorldDir(top);
          });
          commit(s, stage);
        } else {
          progress.accept("Welt gelöscht – beim nächsten Start wird eine neue erzeugt"
              + (s.options.containsKey("seed") ? " (gleicher Seed)." : "."));
        }
      } catch (IOException e) {
        if (stage != null) {
          discard(s, stage);
        }
        throw new UserException("Zurücksetzen fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
      mgr.emit("♻️ Welt von **" + s.name + "** wurde zurückgesetzt", null);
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
        throw new UserException("Map-Wechsel fehlgeschlagen: " + e.getMessage());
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
        throw new UserException("Welt-Upload fehlgeschlagen: " + e.getMessage());
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
      mgr.emit("🌍 **" + s.name + "** hat eine neue Welt bekommen", null);
    });
  }

  /** Dateien eines Servers in eine Vorlage übernehmen. */
  public CompletableFuture<Void> snapshotTemplate(String server, String template, boolean withWorld) {
    ManagedServer s = mgr.require(server);
    Templates t = mgr.templates;
    if (t == null) {
      throw new UserException("Vorlagen sind nicht verfügbar.");
    }
    return CompletableFuture.runAsync(() -> {
      try {
        t.snapshot(mgr.filesOf(s), s.name, template, withWorld);
      } catch (IOException e) {
        throw new UserException("Speichern fehlgeschlagen: " + e.getMessage());
      }
    }, mgr.executor);
  }
}
