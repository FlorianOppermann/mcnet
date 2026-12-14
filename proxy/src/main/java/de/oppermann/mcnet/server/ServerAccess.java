package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Zugriff auf einen Server von außen: Dateien (Dashboard), RCON-Befehle, Konsole und Logs. */
public final class ServerAccess {

  private final ServerManager mgr;

  public volatile RconFn rconHook;

  ServerAccess(ServerManager mgr) {
    this.mgr = mgr;
  }

  private String rel(ManagedServer s, String sub) {
    if (sub == null || sub.isBlank() || sub.equals("/") || sub.equals(".")) {
      return s.name;
    }
    return s.name + "/" + ServerFiles.check(sub);
  }

  public List<ServerFiles.FileInfo> listFiles(String server, String sub) throws IOException {
    ManagedServer s = mgr.require(server);
    return mgr.filesOf(s).list(rel(s, sub));
  }

  public byte[] readFile(String server, String sub, int max) throws IOException {
    ManagedServer s = mgr.require(server);
    return mgr.filesOf(s).read(rel(s, sub), max);
  }

  public void writeFile(String server, String sub, java.io.InputStream in, long size) throws IOException {
    ManagedServer s = mgr.require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException(I18n.tr("serveraccess.dateiname_fehlt"));
    }
    mgr.filesOf(s).write(rel(s, sub), in, size);
  }

  public void deleteFile(String server, String sub) throws IOException {
    ManagedServer s = mgr.require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException(I18n.tr("serveraccess.den_ganzen_server_loeschst_du"));
    }
    mgr.filesOf(s).delete(rel(s, sub));
  }

  /** Für Tests: RCON ersetzen. */
  public interface RconFn {
    List<String> run(ManagedServer s, List<String> commands) throws IOException;
  }

  /** Mehrere RCON-Befehle über eine Verbindung (z. B. Spielerpositionen für die Live-Karte). */
  public List<String> rcon(ManagedServer s, List<String> commands) throws IOException {
    RconFn hook = rconHook;
    if (hook != null) {
      return hook.run(s, commands);
    }
    String password = s.rconPassword != null ? s.rconPassword : mgr.lifecycle().readRconPasswordFile(s);
    if (password == null) {
      throw new IOException(I18n.tr("serveraccess.kein_rcon_passwort_fuer", "name", s.name));
    }
    return RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, commands);
  }

  /** Ist der Knoten des Servers gerade erreichbar (ohne ihn aufzuwecken)? */
  public boolean nodeAwake(ManagedServer s) {
    NodeRegistry.Node n = mgr.nodeOf(s);
    return n.local() || (n.online && !n.poweredOff);
  }

  /** RCON-Befehl (für die Web-Konsole). */
  public CompletableFuture<String> console(String server, String command) {
    ManagedServer s = mgr.require(server);
    return CompletableFuture.supplyAsync(() -> {
      if (!s.running) {
        throw new UserException(I18n.tr("serveraccess.laeuft_nicht", "name", s.name));
      }
      String password = s.rconPassword != null ? s.rconPassword : mgr.lifecycle().readRconPasswordFile(s);
      if (password == null) {
        throw new UserException(I18n.tr("serveraccess.kein_rcon_passwort_fuer_gefunden", "name", s.name));
      }
      try {
        return RconClient.run(mgr.rconHost(s), mgr.rconPort(s), password, List.of(command)).get(0);
      } catch (IOException e) {
        throw new UserException(I18n.tr("serveraccess.rcon_zu_fehlgeschlagen", "name", s.name, "message", e.getMessage()));
      }
    }, mgr.executor);
  }

  public CompletableFuture<String> logsAsync(ManagedServer s, int lines) {
    return CompletableFuture.supplyAsync(() -> mgr.dockerOf(s).logs(s.container(), lines), mgr.executor);
  }
}
