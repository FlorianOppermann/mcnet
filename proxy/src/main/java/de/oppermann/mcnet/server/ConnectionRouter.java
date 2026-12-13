package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.util.Msg;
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

/** Wer darf wohin: Zugangsprüfung beim Verbinden, Aufwecken schlafender Server, Direktverbindungen und Clients, die neuer sind als die Lobby. */
public final class ConnectionRouter {

  private final ServerManager mgr;

  ConnectionRouter(ServerManager mgr) {
    this.mgr = mgr;
  }

  /** Spieler will auf einen gestoppten Server (z. B. per /server name) → erst starten. */
  private volatile java.util.function.BiPredicate<Player, String> accessCheck;

  public void setAccessCheck(java.util.function.BiPredicate<Player, String> check) {
    this.accessCheck = check;
  }

  /** Wartung einzelner Server: liefert die Ablehnung (MiniMessage) oder null. */
  private volatile java.util.function.BiFunction<Player, String, String> joinGate = (p, s) -> null;

  public void setJoinGate(java.util.function.BiFunction<Player, String, String> gate) {
    this.joinGate = gate;
  }

  public String joinDenial(Player p, String server) {
    return joinGate.apply(p, server);
  }

  /** Darf der Spieler auf den Server? (private Spieler-Server) */
  public boolean mayJoin(Player p, String server) {
    java.util.function.BiPredicate<Player, String> c = accessCheck;
    return c == null || c.test(p, server);
  }

  public void handlePreConnect(ServerPreConnectEvent e) {
    String name = e.getOriginalServer().getServerInfo().getName();
    ManagedServer s = mgr.servers.get(name);
    String gate = s == null ? null : joinDenial(e.getPlayer(), name);
    if (gate != null) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      e.getPlayer().sendRichMessage(gate);
      return;
    }
    if (s != null && !mayJoin(e.getPlayer(), name)) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      e.getPlayer().sendRichMessage(Msg.error("<white>" + name + "</white> ist privat – frag den Besitzer nach einer Einladung."));
      return;
    }
    if (s != null && mgr.pregen.pregenActive(name)) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      if (!s.running && !mgr.isPending(name)) {
        connectWhenReady(e.getPlayer(), name, mgr.ensureRunning(name)); // weckt ihn, Vorgenerierung läuft weiter
      } else {
        mgr.pregen.waitForPregen(e.getPlayer(), s);
      }
      return;
    }
    if (s != null && s.direct()) {
      // Velocity kann diese Jar nicht weiterleiten – Spieler verbinden sich selbst
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      if (s.running && !mgr.isPending(name)) {
        sendDirectHint(e.getPlayer(), s, false);
      } else {
        connectWhenReady(e.getPlayer(), name, mgr.ensureRunning(name));
      }
      return;
    }
    if (s == null || (s.running && !mgr.isPending(name))) {
      return;
    }
    e.setResult(ServerPreConnectEvent.ServerResult.denied());
    connectWhenReady(e.getPlayer(), name, mgr.ensureRunning(name));
  }

  /** Hält den Spieler auf dem Laufenden und verbindet ihn, sobald der Server antwortet. */
  public void connectWhenReady(Player p, String name, CompletableFuture<RegisteredServer> f) {
    long t0 = System.currentTimeMillis();
    sendModpackHint(p, mgr.get(name));
    p.sendRichMessage(Msg.info("<aqua>" + name + "</aqua> startet – du wirst automatisch verbunden …"));
    ScheduledTask reminder = mgr.proxy.getScheduler().buildTask(mgr.plugin, () -> {
      if (p.isActive()) {
        long sec = (System.currentTimeMillis() - t0) / 1000;
        p.sendRichMessage(Msg.info("… " + name + " fährt noch hoch (" + sec + " s)"));
      }
    }).delay(20, TimeUnit.SECONDS).repeat(20, TimeUnit.SECONDS).schedule();
    f.whenComplete((rs, err) -> {
      reminder.cancel();
      if (err != null && !Msg.isExpected(err)) {
        mgr.log.error("Start von " + name + " fehlgeschlagen", Msg.unwrap(err));
      }
      if (!p.isActive()) {
        return;
      }
      if (err != null) {
        p.sendRichMessage(Msg.error(Msg.describe(err)));
        return;
      }
      ManagedServer ms = mgr.get(name);
      if (ms != null && mgr.pregen.pregenActive(name)) {
        mgr.pregen.waitForPregen(p, ms);
        return;
      }
      if (ms != null && ms.direct()) {
        sendDirectHint(p, ms, true);
        return;
      }
      p.sendRichMessage(Msg.ok("<aqua>" + name + "</aqua> ist bereit – verbinde …"));
      // kurz warten, damit ViaVersion die Version des frisch gestarteten Servers erkannt hat
      mgr.proxy.getScheduler().buildTask(mgr.plugin, () -> {
        if (p.isActive()) {
          p.createConnectionRequest(rs).fireAndForget();
        }
      }).delay(Math.max(0, mgr.cfg.connectDelaySeconds()), TimeUnit.SECONDS).schedule();
    });
  }

  /** Adresse, über die man direkt auf diesen Server kommt (Name als erste Subdomain). */
  public String directAddress(String name) {
    String a = mgr.addressSupplier.get();
    return name + "." + (a == null ? "<deine-ip>.nip.io" : a);
  }

  /** Adresse für Spieler: bei Direkt-Servern IP:Port, bei Mod-Servern die Subdomain. */
  public String connectAddress(ManagedServer s) {
    if (s.direct()) {
      String a = mgr.addressSupplier.get();
      String host = a == null ? "<server-ip>" : a.replaceFirst(":\\d+$", "");
      return host + ":" + s.publicPort();
    }
    return directAddress(s.name);
  }

  /** Direkt-Server: Adresse zum Hinzufügen im Mehrspieler-Menü. */
  void sendDirectHint(Player p, ManagedServer s, boolean ready) {
    String addr = Msg.esc(connectAddress(s));
    p.sendRichMessage(Msg.info((ready ? "<aqua>" + s.name + "</aqua> ist bereit. " : "")
        + "<yellow>" + Msg.esc(s.options.getOrDefault("jarsoftware", "Diese Server-Jar"))
        + "</yellow> läuft ohne Netzwerk-Anbindung – füge im Mehrspieler-Menü "
        + "<click:copy_to_clipboard:'" + addr + "'><white><u>" + addr + "</u></white></click> hinzu "
        + "<gray>(Klick kopiert)</gray>."));
  }

  /** Hinweis, dass Modpack-Server das Pack im Launcher und die Direktadresse brauchen. */
  public void sendModpackHint(Player p, ManagedServer s) {
    if (s != null && s.type.isModded()) {
      String what = s.pack != null ? Msg.esc(s.pack) : "denselben Mods";
      p.sendRichMessage(Msg.info("<yellow>Mod-Server:</yellow> starte einen Client mit <white>" + what
          + "</white> (" + s.loader + " " + s.version + ") und verbinde dich direkt mit "
          + "<white>" + Msg.esc(directAddress(s.name)) + "</white>"));
    }
  }

  /**
   * Wer sich über name.&lt;adresse&gt; verbindet, will direkt auf diesen Server.
   * Liefert den Server oder null (→ Lobby).
   */
  public ManagedServer routeTarget(Player p) {
    String host = p.getVirtualHost().map(InetSocketAddress::getHostString).orElse("");
    int dot = host.indexOf('.');
    if (dot <= 0) {
      return null;
    }
    return mgr.servers.get(host.substring(0, dot).toLowerCase(Locale.ROOT));
  }

  /**
   * Beim Login über eine Direktadresse: läuft der Server nicht, wird er gestartet und
   * der Spieler bekommt eine Nachricht (Login muss abgebrochen werden – Start dauert zu lange).
   * Liefert den Ablehnungsgrund oder null, wenn der Login weitergehen darf.
   */
  public String checkDirectLogin(Player p) {
    ManagedServer s = routeTarget(p);
    if (s == null) {
      return null;
    }
    String gate = joinDenial(p, s.name);
    if (gate != null) {
      return s.name + " ist gerade in Wartung. Über die Lobby (" + (mgr.addressSupplier.get() == null ? "Hauptadresse"
          : mgr.addressSupplier.get()) + ") kommst du auf die anderen Server.";
    }
    if (s.running && !mgr.isPending(s.name)) {
      return null;
    }
    if (mgr.busy.contains(s.name)) {
      return s.name + " wird gerade gestoppt. Bitte gleich nochmal versuchen.";
    }
    boolean already = mgr.isPending(s.name);
    mgr.ensureRunning(s.name).exceptionally(t -> {
      mgr.log.warn("Start von " + s.name + " (Direktverbindung) fehlgeschlagen: " + Msg.unwrap(t).getMessage());
      return null;
    });
    String wait = s.type.isModded() ? "ein paar Minuten" : "etwa eine Minute";
    return s.name + (already ? " startet noch" : " wird gestartet") + " – verbinde dich in " + wait
        + " nochmal.";
  }

  /** Protokoll/Version der Lobby (alle 30 s per Ping), 0/null = unbekannt. */
  public volatile int lobbyProtocol;

  public volatile String lobbyVersion;

  private final Map<java.util.UUID, String> newerRoute = new ConcurrentHashMap<>();

  void refreshLobbyVersion() {
    try {
      Optional<RegisteredServer> lobby = mgr.proxy == null ? Optional.empty() : mgr.proxy.getServer(mgr.cfg.lobbyServer());
      if (lobby.isEmpty()) {
        return;
      }
      ServerPing p = lobby.get().ping().get(5, TimeUnit.SECONDS);
      if (p != null && p.getVersion() != null && p.getVersion().getProtocol() > 0) {
        lobbyProtocol = p.getVersion().getProtocol();
        lobbyVersion = ServerManager.parseMcVersion(p.getVersion().getName());
      }
    } catch (Exception e) {
      // Lobby gerade nicht erreichbar – alter Stand bleibt
    }
  }

  /**
   * Client ist neuer als die Lobby (z. B. 26.4-Client, Lobby noch 26.3, ViaVersion kann 26.4 noch nicht):
   * passender Server mit genau dieser Version – laufende zuerst, dann die mit den meisten Spielern.
   */
  public ManagedServer newerClientTarget(int clientProtocol, String clientVersion) {
    int lp = lobbyProtocol;
    if (lp <= 0 || clientProtocol <= lp) {
      return null;
    }
    ManagedServer best = null;
    for (ManagedServer s : mgr.servers.values()) {
      if (s.direct() || mgr.pregen.pregenActive(s.name)) {
        continue;
      }
      boolean match = (s.protocol > 0 && s.protocol == clientProtocol)
          || (s.protocol <= 0 && clientVersion != null && clientVersion.equals(s.mcVersion));
      if (!match) {
        continue;
      }
      if (best == null || (s.running && !best.running)
          || (s.running == best.running && playerCount(s) > playerCount(best))) {
        best = s;
      }
    }
    return best;
  }

  private static int playerCount(ManagedServer s) {
    return s.registered == null ? 0 : s.registered.getPlayersConnected().size();
  }

  /**
   * Beim Login: Client neuer als die Lobby → direkt auf einen passenden Server (läuft er nicht,
   * wird er gestartet und der Login mit Hinweis beendet). Liefert den Ablehnungsgrund oder null.
   */
  public String checkNewerClient(Player p) {
    if (routeTarget(p) != null || p.getProtocolVersion() == null) {
      return null;
    }
    String cv = p.getProtocolVersion().getMostRecentSupportedVersion();
    ManagedServer s = newerClientTarget(p.getProtocolVersion().getProtocol(), cv);
    if (s == null || joinDenial(p, s.name) != null) {
      return null; // nichts Passendes – vielleicht klappt es über ViaVersion
    }
    if (s.running && !mgr.isPending(s.name)) {
      newerRoute.put(p.getUniqueId(), s.name);
      return null;
    }
    if (mgr.busy.contains(s.name)) {
      return s.name + " wird gerade gestoppt. Bitte gleich nochmal versuchen.";
    }
    mgr.ensureRunning(s.name).exceptionally(t -> {
      mgr.log.warn("Start von " + s.name + " (Client " + cv + ") fehlgeschlagen: " + Msg.unwrap(t).getMessage());
      return null;
    });
    return "Die Lobby läuft noch auf " + (lobbyVersion != null ? lobbyVersion : "einer älteren Version")
        + " – dein Minecraft " + cv + " passt dort nicht. " + s.name + " (" + s.versionLabel()
        + ") wird gestartet – verbinde dich in " + (s.type.isModded() ? "ein paar Minuten" : "etwa einer Minute")
        + " nochmal, dann landest du direkt dort.";
  }

  /** Beim Login gemerkter Server für einen zu neuen Client (einmalig). */
  public ManagedServer takeNewerRoute(Player p) {
    String name = newerRoute.remove(p.getUniqueId());
    ManagedServer s = name == null ? null : mgr.servers.get(name);
    if (s == null) {
      return null;
    }
    String lv = lobbyVersion;
    CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS).execute(() -> p.sendRichMessage(Msg.info(
        "Die Lobby läuft noch auf " + Msg.esc(lv != null ? lv : "einer älteren Version")
        + " – deshalb bist du direkt auf <aqua>" + s.name + "</aqua>. Andere Server mit deiner Version: <white>/mc list</white>.")));
    return s;
  }

  /** Spieler auf einem Direkt-Server (per RCON "list"); -1 = unbekannt, dann nicht schlafen legen. */
  int directPlayers(ManagedServer s) {
    try {
      List<String> out = mgr.access().rcon(s, List.of("list"));
      java.util.regex.Matcher m = Pattern.compile("(\\d+)").matcher(out.isEmpty() ? "" : out.get(0));
      int n = m.find() ? Integer.parseInt(m.group(1)) : -1;
      s.directPlayers = Math.max(0, n);
      return n;
    } catch (IOException | RuntimeException e) {
      return -1;
    }
  }
}
