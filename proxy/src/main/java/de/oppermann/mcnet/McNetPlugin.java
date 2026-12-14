package de.oppermann.mcnet;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.ResultedEvent;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.command.LanguageCommand;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.command.StatsCommands;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.social.NetworkChat;
import de.oppermann.mcnet.social.Party;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.web.Web;
import de.oppermann.mcnet.web.WebAccounts;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.slf4j.Logger;

@Plugin(id = "mcnet", name = "mcnet", version = BuildConstants.VERSION,
    description = "Minecraft-Server on the go: dynamische Server per Docker",
    authors = {"Florian Oppermann"})
public final class McNetPlugin {

  private final ProxyServer proxy;
  private final Logger log;
  private final Path dataDir;
  private volatile ServerManager manager;
  private volatile McCommand mc;
  private volatile NetworkState state;
  private volatile LobbyBridge bridge;
  private volatile NetworkChat chat;
  private volatile DiscordBot discord;

  private volatile Web web;

  private volatile PerformanceMonitor monitor;

  private volatile Web mapWeb;

  private volatile LiveMap liveMap;

  private volatile PlaytimeStats stats;

  private volatile GameStats gameStats;

  private volatile Party party;

  private volatile ModerationService tools;

  @Inject
  public McNetPlugin(ProxyServer proxy, Logger log, @DataDirectory Path dataDir) {
    this.proxy = proxy;
    this.log = log;
    this.dataDir = dataDir;
  }

  @Subscribe
  public void onInit(ProxyInitializeEvent e) {
    Settings cfg;
    try {
      cfg = Settings.fromEnv();
    } catch (RuntimeException ex) {
      log.error("mcnet ist NICHT aktiv – Konfiguration fehlerhaft: " + ex.getMessage());
      return;
    }
    NetworkState st = NetworkState.load(dataDir.resolve("state.json"), log);
    state = st;
    Languages.init(st, System.getenv("MCNET_LANGUAGE"));
    ServerManager mgr = new ServerManager(proxy, this, log, st.applyTo(cfg));
    log.info("Knoten: " + mgr.loadNodes(dataDir.resolve("nodes.properties")));
    try {
      mgr.init();
    } catch (RuntimeException ex) {
      // Docker evtl. noch nicht bereit – der Idle-Tick gleicht später erneut ab
      log.warn("Erster Abgleich mit Docker fehlgeschlagen: " + ex.getMessage());
    }
    mgr.setAddressSupplier(st::address);
    mgr.setNetworkState(st);
    mgr.setTemplates(new Templates(dataDir));
    mgr.setJarStage(dataDir.resolve("jar-uploads"));
    mgr.setBackups(new BackupService(mgr, st, log, cfg.timezone()));
    mgr.setPacks(new PluginPacks(dataDir, log));
    ModpackCreator modpacks = new ModpackCreator(mgr, dataDir, log);
    modpacks.publicBase = () -> {
      LiveMap lm = liveMap;
      String u = lm == null ? null : lm.url();
      return u == null ? null : u.replaceFirst("map/$", "");
    };
    mgr.setModpacks(modpacks);
    manager = mgr;

    McCommand mc = new McCommand(proxy, mgr, st, cfg);
    this.mc = mc;
    mgr.routing().setAccessCheck(mc::canAccess);
    mgr.updater().setCurseForgeKey(System.getenv("MCNET_CF_API_KEY"));
    PlaytimeStats stats = new PlaytimeStats(dataDir.resolve("stats.json"), log, cfg.timezone());
    this.stats = stats;
    mc.setStats(stats);
    GameStats gameStats = new GameStats(mgr, stats, dataDir.resolve("gamestats.json"), log, cfg.timezone());
    this.gameStats = gameStats;
    mgr.setGameStats(gameStats);
    Party party = new Party(proxy, mgr);
    this.party = party;
    bridge = new LobbyBridge(mgr, mc, st, log);
    bridge.setStats(stats);
    AuditLog audit = new AuditLog(dataDir.resolve("audit.log"), log, 90);
    ModerationService tools = new ModerationService(proxy, mgr, st, mc, new ModerationStore(dataDir.resolve("moderation.json"), log), audit);
    this.tools = tools;
    mc.setTools(tools);
    bridge.setTools(tools);
    tools.setLobbyRefresh(bridge::pushRefresh);
    mgr.routing().setJoinGate(tools::serverDenial);
    party.setMuteCheck(tools::muteText);
    proxy.getChannelRegistrar().register(LobbyBridge.CHANNEL);
    CommandManager cm = proxy.getCommandManager();
    cm.register(cm.metaBuilder("mc").aliases("mcnet").plugin(this).build(), mc);
    cm.register(cm.metaBuilder("lobby").aliases("hub").plugin(this).build(),
        new McCommand.LobbyCommand(mc));
    cm.register(cm.metaBuilder("stats").aliases("statistik").plugin(this).build(), new StatsCommands.StatsCommand(mc));
    cm.register(cm.metaBuilder("lang").aliases("language", "sprache").plugin(this).build(),
        new LanguageCommand(() -> bridge));
    NetworkChat nc = new NetworkChat(proxy, st);
    chat = nc;
    cm.register(cm.metaBuilder("msg").aliases("tell", "w", "whisper").plugin(this).build(),
        nc.msgCommand());
    cm.register(cm.metaBuilder("r").aliases("reply").plugin(this).build(), nc.replyCommand());
    cm.register(cm.metaBuilder("chat").plugin(this).build(), nc.chatCommand());
    cm.register(cm.metaBuilder("find").plugin(this).build(), nc.findCommand());
    cm.register(cm.metaBuilder("party").aliases("p").plugin(this).build(), Party.partyCommand(party));
    cm.register(cm.metaBuilder("pc").plugin(this).build(), Party.partyChat(party));
    cm.register(cm.metaBuilder("invite").plugin(this).build(), Party.inviteCommand(party, mc, st));
    for (String sub : java.util.List.of("ban", "unban", "mute", "unmute", "kick", "warn", "history", "reports")) {
      cm.register(cm.metaBuilder(sub).plugin(this).build(), mc.shortcut(sub, true));
    }
    cm.register(cm.metaBuilder("report").aliases("melden").plugin(this).build(), mc.shortcut("report", false));
    startMap(mgr, mc, st);
    cm.register(cm.metaBuilder("map").aliases("karte").plugin(this).build(), mc.mapCommands().mapCommand());
    nc.setMuteCheck(tools::muteText);
    nc.setLobby(() -> mgr.settings().lobbyServer());
    DiscordBot dc = new DiscordBot(proxy, mgr, st, log, dataDir);
    discord = dc;
    dc.setNetworkChat(nc);
    nc.setDiscord(dc);
    mc.setDiscord(dc);
    mgr.setEvents(dc::event);
    PerformanceMonitor monitor = new PerformanceMonitor(mgr, dataDir.resolve("perf"), log);
    this.monitor = monitor;
    monitor.setDiscord(dc::event);
    mgr.setMonitor(monitor);
    dc.setAdminCheck(mc::isAdminName);
    dc.setAudit(audit);
    tools.setDiscord(dc);
    log.info(dc.reload());

    startWeb(mgr, mc, bridge);
    SetupAssistant setup = new SetupAssistant(mgr, st, mc::webUrl, dc::isEnabled, dataDir.getParent());
    mc.setSetup(setup, bridge);
    bridge.setSetup(setup);

    proxy.getScheduler().buildTask(this, () -> java.util.concurrent.CompletableFuture.runAsync(monitor::tick))
        .delay(75, TimeUnit.SECONDS).repeat(60, TimeUnit.SECONDS).schedule();
    proxy.getScheduler().buildTask(this, mgr::idleTick)
        .delay(30, TimeUnit.SECONDS).repeat(30, TimeUnit.SECONDS).schedule();
    proxy.getScheduler().buildTask(this, tools::tick)
        .delay(15, TimeUnit.SECONDS).repeat(30, TimeUnit.SECONDS).schedule();
    proxy.getScheduler().buildTask(this, () -> {
      stats.tick(proxy.getAllPlayers().stream().map(Player::getUsername).toList(), System.currentTimeMillis());
      stats.save();
      try {
        gameStats.tick();
      } catch (RuntimeException ex) {
        log.warn("Spielerstatistik: " + ex.getMessage());
      }
      gameStats.save();
    }).delay(60, TimeUnit.SECONDS).repeat(60, TimeUnit.SECONDS).schedule();
    // erste Update-Prüfung kurz nach dem Start
    proxy.getScheduler().buildTask(this, () -> java.util.concurrent.CompletableFuture.runAsync(mgr.updater()::checkUpdates))
        .delay(2, TimeUnit.MINUTES).schedule();
  }

  /**
   * Live-Karte: öffentlicher Server auf MCNET_MAP_PORT (Standard 8100, 0 = aus) und unter /map im Dashboard.
   * MCNET_MAP_URL überschreibt die Adresse für /map, MCNET_MAP_PUBLIC_PORT ist der Port von außen.
   */
  private void startMap(ServerManager mgr, McCommand mc, NetworkState st) {
    int port = intEnv("MCNET_MAP_PORT", 8100);
    if (port <= 0) {
      log.info("Live-Karte ist aus (MCNET_MAP_PORT=0)");
      return;
    }
    LiveMap m = new LiveMap(mgr, st, dataDir.resolve("map-cache"), log);
    m.setOnline(() -> java.util.List.copyOf(proxy.getAllPlayers()));
    m.setPublicUrl(System.getenv().getOrDefault("MCNET_MAP_URL", ""), intEnv("MCNET_MAP_PUBLIC_PORT", port));
    liveMap = m;
    mc.setMap(m);
    bridge.setMap(m);
    try {
      Web w = Web.publicMap(port, m, log);
      w.setModpacks(mgr.modpacks());
      w.setGameStats(mgr.gameStats());
      w.start();
      mapWeb = w;
      log.info("Live-Karte läuft auf Port " + port + (m.url() == null ? "" : " – " + m.url()));
    } catch (java.io.IOException | RuntimeException ex) {
      log.error("Live-Karte konnte nicht starten: " + ex.getMessage());
    }
    proxy.getScheduler().buildTask(this, m::pollPlayers).delay(10, TimeUnit.SECONDS).repeat(3, TimeUnit.SECONDS).schedule();
    proxy.getScheduler().buildTask(this, m::cleanup).delay(5, TimeUnit.MINUTES).repeat(30, TimeUnit.MINUTES).schedule();
    proxy.getScheduler().buildTask(this, m::rebuildIfNeeded).delay(45, TimeUnit.SECONDS).schedule();
  }

  private int intEnv(String name, int def) {
    String v = System.getenv().getOrDefault(name, "").trim();
    if (v.isEmpty()) {
      return def;
    }
    try {
      return Integer.parseInt(v);
    } catch (NumberFormatException e) {
      log.warn(name + " ungültig: " + v);
      return def;
    }
  }

  /** Dashboard auf MCNET_WEB_PORT (Standard 8080, 0 = aus) – erreichbar über tailscale serve. */
  private void startWeb(ServerManager mgr, McCommand mc, LobbyBridge bridge) {
    String portText = System.getenv().getOrDefault("MCNET_WEB_PORT", "8080").trim();
    int port;
    try {
      port = Integer.parseInt(portText);
    } catch (NumberFormatException ex) {
      log.warn("MCNET_WEB_PORT ungültig: " + portText);
      return;
    }
    if (port <= 0) {
      log.info("Dashboard ist aus (MCNET_WEB_PORT=0)");
      return;
    }
    try {
      WebAccounts acc = new WebAccounts(dataDir.resolve("web-accounts.json"));
      Web w = new Web(port, acc, mgr, mc, bridge, log);
      w.setTools(tools);
      w.setMap(liveMap);
      w.setModpacks(mgr.modpacks());
      w.setGameStats(mgr.gameStats());
      w.setMonitor(monitor);
      w.start();
      web = w;
      String url = System.getenv().getOrDefault("MCNET_WEB_URL", "").trim();
      mc.setWeb(acc, url);
      log.info("Dashboard läuft auf Port " + port + (url.isEmpty() ? "" : " – " + url));
    } catch (java.io.IOException | RuntimeException ex) {
      log.error("Dashboard konnte nicht starten: " + ex.getMessage());
    }
  }

  @Subscribe
  public void onLogin(LoginEvent e) {
    Languages.run(e.getPlayer(), () -> {
      NetworkState st = state;
      McCommand cmd = mc;
      ModerationService t = tools;
      if (st == null || cmd == null) {
        return;
      }
      Player p = e.getPlayer();
      // Bann und Wartung zuerst – gelten auch für Spieler auf der Whitelist
      String deny = t == null ? null : t.loginDenial(p);
      if (deny != null) {
        log.info(p.getUsername() + " abgewiesen (Bann/Wartung)");
        e.setResult(ResultedEvent.ComponentResult.denied(ModerationService.mm(deny)));
        return;
      }
      if (!st.whitelistOn()) {
        return;
      }
      // Eingeladene von Spieler-Servern dürfen auch ohne Whitelist ins Netzwerk
      if (cmd.isAdmin(p) || st.isWhitelisted(p.getUsername(), p.getUniqueId()) || st.invitedAnywhere(p.getUsername())) {
        return;
      }
      log.info(p.getUsername() + " abgewiesen (nicht auf der Whitelist)");
      e.setResult(ResultedEvent.ComponentResult.denied(
          Component.text(I18n.tr("mcnetplugin.du_stehst_nicht_auf_whitelist"))));
    });
  }

  /** Direktverbindung (name.adresse): schlafenden Server wecken und Login mit Hinweis beenden. */
  @Subscribe(priority = -100)
  public void onLoginDirect(LoginEvent e) {
    Languages.run(e.getPlayer(), () -> {
      ServerManager mgr = manager;
      if (mgr == null || !e.getResult().isAllowed()) {
        return;
      }
      String reason = mgr.routing().checkDirectLogin(e.getPlayer());
      if (reason == null) {
        reason = mgr.routing().checkNewerClient(e.getPlayer());
      }
      if (reason != null) {
        e.setResult(ResultedEvent.ComponentResult.denied(Component.text(reason)));
      }
    });
  }

  @Subscribe
  public void onChooseServer(PlayerChooseInitialServerEvent e) {
    Languages.run(e.getPlayer(), () -> {
      ServerManager mgr = manager;
      ManagedServer target = mgr == null ? null : mgr.routing().routeTarget(e.getPlayer());
      if (target == null && mgr != null) {
        target = mgr.routing().takeNewerRoute(e.getPlayer()); // Client neuer als die Lobby
      }
      if (target != null && target.running && target.registered != null
          && mgr.routing().joinDenial(e.getPlayer(), target.name) == null) {
        e.setInitialServer(target.registered);
      }
    });
  }

  @Subscribe
  public void onChat(PlayerChatEvent e) {
    Languages.run(e.getPlayer(), () -> {
      NetworkChat nc = chat;
      if (nc != null) {
        nc.onChat(e);
      }
    });
  }

  @Subscribe
  public void onPluginMessage(PluginMessageEvent e) {
    LobbyBridge b = bridge;
    if (b != null) {
      b.onMessage(e);
    }
  }

  @Subscribe
  public void onPing(ProxyPingEvent e) {
    NetworkState st = state;
    ModerationService t = tools;
    String maint = t == null ? null : t.maintenanceMotd();
    if (maint != null) {
      try {
        // fremde Protokollnummer: der Client zeigt "Wartung" rot statt der Spielerzahl
        e.setPing(e.getPing().asBuilder()
            .description(ModerationService.mm(maint))
            .version(new ServerPing.Version(1, "Wartung"))
            .build());
      } catch (RuntimeException ex) {
        log.warn("Wartungs-MOTD: " + ex.getMessage());
      }
      return;
    }
    String motd = st == null ? null : st.motd();
    if (motd == null || motd.isBlank()) {
      return;
    }
    try {
      e.setPing(e.getPing().asBuilder()
          .description(MiniMessage.miniMessage().deserialize(motd, new TagResolver[0]))
          .build());
    } catch (RuntimeException ex) {
      log.warn("MOTD ungültig: " + ex.getMessage());
    }
  }

  @Subscribe
  public void onPreConnect(ServerPreConnectEvent e) {
    Languages.run(e.getPlayer(), () -> {
      ServerManager mgr = manager;
      if (mgr != null) {
        mgr.routing().handlePreConnect(e);
      }
    });
  }

  @Subscribe
  public void onPostLogin(PostLoginEvent e) {
    Languages.run(e.getPlayer(), () -> {
      Player p = e.getPlayer();
      proxy.getScheduler().buildTask(this, () -> {
        ModerationService t = tools;
        if (p.isActive() && t != null) {
          t.onJoin(p);
        }
        if (p.isActive() && manager != null) {
          p.sendRichMessage(I18n.tr("mcnetplugin.willkommen_mc_list_zeigt_alle", "PREFIX", Msg.PREFIX));
        }
      }).delay(2, TimeUnit.SECONDS).schedule();
    });
  }

  @Subscribe
  public void onServerConnected(ServerConnectedEvent e) {
    Languages.run(e.getPlayer(), () -> {
      String server = e.getServer().getServerInfo().getName();
      PlaytimeStats s = stats;
      if (s != null) {
        s.connected(e.getPlayer().getUniqueId(), e.getPlayer().getUsername(), server, System.currentTimeMillis());
      }
      GameStats gs = gameStats;
      if (gs != null) {
        gs.seen(e.getPlayer().getUniqueId(), e.getPlayer().getUsername());
      }
      Party pt = party;
      if (pt != null) {
        pt.onServerConnected(e.getPlayer(), server);
      }
    });
  }

  @Subscribe
  public void onDisconnect(DisconnectEvent e) {
    Languages.run(e.getPlayer(), () -> {
      PlaytimeStats s = stats;
      if (s != null) {
        s.disconnected(e.getPlayer().getUniqueId(), System.currentTimeMillis());
      }
      Party pt = party;
      if (pt != null) {
        pt.leave(e.getPlayer().getUniqueId(), false);
      }
    });
  }

  @Subscribe
  public void onShutdown(ProxyShutdownEvent e) {
    PlaytimeStats st0 = stats;
    if (st0 != null) {
      st0.disconnectAll(System.currentTimeMillis());
      st0.save();
    }
    GameStats gs0 = gameStats;
    if (gs0 != null) {
      gs0.save();
    }
    PerformanceMonitor mon = monitor;
    if (mon != null) {
      mon.stop();
    }
    ServerManager mgr = manager;
    if (mgr != null) {
      mgr.shutdown();
    }
    Web mw = mapWeb;
    if (mw != null) {
      mw.stop();
    }
    LiveMap lm = liveMap;
    if (lm != null) {
      lm.stop();
    }
    DiscordBot dc = discord;
    if (dc != null) {
      dc.shutdown();
    }
    Web w = web;
    if (w != null) {
      w.stop();
    }
  }
}
