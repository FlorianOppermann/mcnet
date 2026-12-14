package de.oppermann.mcnet.lobby;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import de.oppermann.mcnet.command.CreateWizard;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.server.UpdateChecker;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;

/**
 * Kanal "mcnet:main" zwischen Velocity und dem Lobby-Plugin.
 * Die Lobby fragt Daten ab ("meta", "servers", …) oder löst /mc-Befehle aus ("cmd").
 * Rechte prüft immer Velocity – die Lobby ist nur Oberfläche.
 */
public final class LobbyBridge {

  public static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create("mcnet", "main");
  /** Ab Protokoll 771 (1.21.6) können Clients Dialog-Fenster anzeigen. */
  static final int DIALOG_PROTOCOL = 771;

  private final ServerManager mgr;
  private final McCommand mc;
  private final NetworkState state;
  private final Logger log;

  private volatile PlaytimeStats stats;

  private final java.util.concurrent.atomic.AtomicInteger boardCounter = new java.util.concurrent.atomic.AtomicInteger();

  private volatile ModerationService tools;

  private volatile LiveMap map;

  private volatile SetupAssistant setup;

  public LobbyBridge(ServerManager mgr, McCommand mc, NetworkState state, Logger log) {
    this.mgr = mgr;
    this.mc = mc;
    this.state = state;
    this.log = log;
  }

  public void onMessage(PluginMessageEvent e) {
    if (!CHANNEL.getId().equals(e.getIdentifier().getId())) {
      return;
    }
    // Nie weiterleiten – sonst könnten Clients der Lobby Antworten vortäuschen
    e.setResult(PluginMessageEvent.ForwardResult.handled());
    if (!(e.getSource() instanceof ServerConnection conn)) {
      return; // kam vom Client
    }
    if (!conn.getServerInfo().getName().equals(mgr.settings().lobbyServer())) {
      return; // nur die Lobby darf fragen
    }
    Player p = conn.getPlayer();
    Map<String, Object> req;
    try {
      req = Json.obj(Json.parse(new String(e.getData(), StandardCharsets.UTF_8)));
    } catch (RuntimeException ex) {
      log.warn("Ungültige Nachricht von der Lobby: " + ex.getMessage());
      return;
    }
    Object id = req.get("id");
    String action = Json.str(req, "action");
    String lang = Languages.of(p);
    try {
      Object data = handle(p, action == null ? "" : action, req);
      if (data instanceof java.util.concurrent.CompletableFuture<?> f) {
        f.whenComplete((d, err) -> {
          if (err != null) {
            if (!Msg.isExpected(err)) {
              log.warn("Lobby-Aktion '" + action + "' fehlgeschlagen", Msg.unwrap(err));
            } else {
              log.info("Lobby-Aktion '" + action + "': " + Msg.unwrap(err).getMessage());
            }
            respondError(conn, id, lang, Msg.isExpected(err) ? Msg.unwrap(err).getMessage()
                : I18n.tr("lobbybridge.fehler", "message", Msg.unwrap(err).getMessage()));
          } else {
            respond(conn, id, lang, d);
          }
        });
        return;
      }
      respond(conn, id, lang, data);
    } catch (UserException ex) {
      respondError(conn, id, lang, ex.getMessage());
    } catch (RuntimeException ex) {
      log.error("Lobby-Aktion '" + action + "' fehlgeschlagen", ex);
      respondError(conn, id, lang, I18n.tr("lobbybridge.interner_fehler", "message", ex.getMessage()));
    }
  }

  private void respondError(ServerConnection conn, Object id, String lang, String error) {
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("re", id);
    res.put("lang", lang);
    res.put("langDefault", I18n.defaultLanguage());
    res.put("ok", false);
    res.put("error", error);
    send(conn, id, res);
  }

  /** Antwort an die Lobby; "lang" sagt ihr, in welcher Sprache sie diesem Spieler Texte zeigt. */
  private void respond(ServerConnection conn, Object id, String lang, Object data) {
    Map<String, Object> res = new LinkedHashMap<>();
    res.put("re", id);
    res.put("lang", lang);
    res.put("langDefault", I18n.defaultLanguage());
    res.put("data", data);
    res.put("ok", true);
    send(conn, id, res);
  }

  private void send(ServerConnection conn, Object id, Map<String, Object> res) {
    byte[] out = Json.write(res).getBytes(StandardCharsets.UTF_8);
    if (out.length > 30_000) {
      log.warn("Antwort an die Lobby zu groß (" + out.length + " Bytes) – gekürzt");
      Map<String, Object> err = new LinkedHashMap<>();
      err.put("re", id);
      err.put("ok", false);
      err.put("error", I18n.tr("lobbybridge.answer_too_large"));
      out = Json.write(err).getBytes(StandardCharsets.UTF_8);
    }
    conn.sendPluginMessage(CHANNEL, out);
  }

  /** Auch vom Web-Dashboard genutzt (src ist dann eine WebSource). */
  public Object handle(CommandSource p, String action, Map<String, Object> req) {
    return I18n.with(Languages.of(p), () -> handleInLanguage(p, action, req));
  }

  private Object handleInLanguage(CommandSource p, String action, Map<String, Object> req) {
    boolean admin = mc.isAdmin(p);
    switch (action) {
      case "meta" -> {
        Settings c = mgr.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("admin", admin);
        boolean staff = mc.isStaff(p);
        m.put("staff", staff);
        m.put("mod", staff && !admin);
        ModerationService t = tools;
        if (t != null && p instanceof Player mp) {
          ModerationStore.Punishment mute = t.activeMute(mp);
          if (mute != null) {
            m.put("muted", I18n.tr("lobbybridge.du_bist_stummgeschaltet", "remaining", ModerationStore.remaining(mute, System.currentTimeMillis()), "value", (mute.reason == null ? "" : ": " + mute.reason)));
          }
        }
        // Bedrock-Spieler (Floodgate: UUID beginnt mit Nullen) bekommen den Chat-Assistenten statt Dialogen
        m.put("dialogs", p instanceof Player pl && pl.getProtocolVersion().getProtocol() >= DIALOG_PROTOCOL
            && pl.getUniqueId().getMostSignificantBits() != 0);
        boolean creator = !admin && p instanceof Player cp && state.isCreator(cp.getUsername());
        m.put("creator", creator);
        if (creator) {
          String me = ((Player) p).getUsername();
          long owned = mgr.all().stream().filter(x -> mc.isOwner(me, x.name)).count();
          m.put("quota", Math.max(0, state.playerServers() - owned));
          m.put("playerRam", Settings.formatRam(state.playerRamMb()));
        }
        m.put("nodes", mgr.nodes().all().stream().map(n -> n.name).toList());
        if (admin) {
          List<String> types = new ArrayList<>(CreateWizard.TYPES);
          types.add("custom"); // eigene Jar nur für Admins
          m.put("types", types);
        } else {
          m.put("types", CreateWizard.TYPES);
        }
        m.put("versions", McCommand.VERSION_HINTS);
        m.put("defaultRam", c.defaultRam());
        m.put("maxRam", Settings.formatRam(c.maxRamMb()));
        int maxAll = c.maxRamMb();
        for (NodeRegistry.Node n : mgr.nodes().remote()) {
          maxAll = Math.max(maxAll, n.maxRamMb);
        }
        m.put("maxRamAll", Settings.formatRam(maxAll));
        if (creator) { // Spieler-Server: nur Hetzner, eigenes RAM-Limit
          m.put("nodes", List.of(NodeRegistry.LOCAL));
          m.put("maxRam", Settings.formatRam(state.playerRamMb()));
          m.put("maxRamAll", Settings.formatRam(state.playerRamMb()));
          m.put("defaultRam", Settings.formatRam(Math.min(MinecraftVersions.parseRamMb(c.defaultRam()), state.playerRamMb())));
        }
        m.put("whitelist", state.whitelistOn());
        SetupAssistant su = setup;
        if (admin && su != null && su.show()) {
          m.put("setup", su.doneCount() + "/" + SetupAssistant.STEPS.size());
        }
        return m;
      }
      case "servers" -> {
        List<Object> list = new ArrayList<>();
        int running = 0;
        Player viewer = p instanceof Player vp ? vp : null;
        for (ManagedServer s : mgr.all()) {
          // private Spieler-Server sieht nur, wer rein darf
          if (viewer != null && !admin && !mgr.routing().mayJoin(viewer, s.name)) {
            continue;
          }
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("name", s.name);
          m.put("type", s.type.id());
          m.put("version", s.version);
          m.put("versionLabel", s.versionLabel());
          if (s.mcVersion != null) {
            m.put("mcVersion", s.mcVersion);
          }
          m.put("ram", s.ram);
          m.put("owner", s.owner);
          if (s.pack != null) {
            m.put("pack", s.pack);
          }
          if (s.type.isModded()) {
            m.put("modded", true);
            m.put("loader", s.loader);
            m.put("direct", mgr.routing().directAddress(s.name));
          }
          if (s.type == ServerType.CUSTOM) {
            m.put("software", s.options.getOrDefault("jarsoftware", "eigene Jar"));
            if (s.direct()) {
              m.put("directOnly", true);
              m.put("direct", mgr.routing().connectAddress(s));
            }
          }
          NetworkState.Pregen pg = mgr.pregen().pregenOf(s.name);
          if (pg != null) {
            Map<String, Object> pm = new LinkedHashMap<>(pg.json());
            pm.put("text", mgr.pregen().pregenText(s.name));
            m.put("pregen", pm);
          }
          if ("experimental".equals(s.options.get("channel"))) {
            m.put("experimental", true);
          }
          m.put("alwaysOn", state.isAlwaysOn(s.name));
          m.put("node", s.node);
          m.put("hasMap", s.options.containsKey("map"));
          if (s.tps != null) {
            m.put("tps", Math.round(s.tps * 10) / 10.0);
          }
          UpdateChecker.Update up = mgr.updater().updateFor(s.name);
          if (up != null) {
            m.put("update", up.to() == null ? up.toId() : up.to());
            m.put("updateFrom", up.from());
          }
          if (s.options.get("packlabel") != null) {
            m.put("packVersion", s.options.get("packlabel"));
          }
          if (state.hasAccessEntry(s.name)) {
            m.put("playerServer", true);
            m.put("access", state.isPrivate(s.name) ? "private" : "open");
            m.put("members", state.members(s.name));
          }
          if (viewer != null) {
            m.put("own", mc.isOwner(viewer.getUsername(), s.name));
          }
          DockerClient.Usage u = s.usage;
          if (s.running && u != null) {
            m.put("memMb", u.memMb());
            m.put("limitMb", u.limitMb());
            m.put("cpu", Math.round(u.cpuPercent()));
          }
          String status = mgr.isPending(s.name) ? "starting" : mgr.isBusy(s.name) ? "busy"
              : s.running ? "running" : "sleeping";
          m.put("status", status);
          m.put("chat", !state.isChatExcluded(s.name));
          if (state.hasLiveMap(s.name)) {
            m.put("livemap", true);
          }
          NetworkState.Maint mt = state.maintenance(s.name);
          if (mt != null) {
            m.put("maintenance", maintJson(mt));
          }
          m.put("players", s.direct() ? s.directPlayers
              : s.registered == null ? 0 : s.registered.getPlayersConnected().size());
          if (s.running) {
            running++;
          }
          list.add(m);
          if (list.size() >= 45) {
            break;
          }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("servers", list);
        m.put("online", mgr.settings() == null ? 0 : onlineCount());
        HostStats.Mem hm = HostStats.memory();
        if (hm != null) {
          m.put("hostFreeMb", hm.availableMb());
          m.put("hostTotalMb", hm.totalMb());
        }
        m.put("running", running);
        m.put("maxRunning", mgr.settings().maxRunning());
        NetworkState.Maint net = state.maintenance(null);
        if (net != null) {
          m.put("networkMaintenance", maintJson(net));
        }
        LiveMap lm = map;
        if (lm != null) {
          m.put("mapUrl", lm.url() == null ? "/map/" : lm.url());
        }
        return m;
      }
      case "setup" -> {
        requireAdmin(admin);
        SetupAssistant s = setup;
        if (s == null) {
          throw new UserException(I18n.tr("lobbybridge.assistent_nicht_verfuegbar"));
        }
        s.apply(Json.str(req, "op"), Json.str(req, "step"));
        return s.status();
      }
      case "settings" -> {
        requireAdmin(admin);
        Settings c = mgr.settings();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("maxrunning", c.maxRunning());
        m.put("defaultram", c.defaultRam());
        m.put("maxram", Settings.formatRam(c.maxRamMb()));
        m.put("idle", c.idleMinutes());
        m.put("motd", state.motd() == null ? "" : state.motd());
        m.put("address", state.address() == null ? "" : state.address());
        m.put("restart", state.restartTime() == null ? "" : state.restartTime());
        return m;
      }
      case "whitelist" -> {
        requireAdmin(admin);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", state.whitelistOn());
        m.put("players", state.whitelistNames());
        return m;
      }
      case "admins" -> {
        requireAdmin(admin);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("fixed", new ArrayList<>(mgr.settings().admins()));
        m.put("extra", state.extraAdmins());
        return m;
      }
      case "templates" -> {
        requireAdmin(admin);
        List<Object> list = new ArrayList<>();
        Templates tp = mgr.templates();
        if (tp != null) {
          for (Templates.Template t : tp.list()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", t.name());
            m.put("type", t.type());
            m.put("version", t.version());
            m.put("ram", t.ram() == null ? "" : t.ram());
            m.put("files", t.hasFiles());
            m.put("world", t.withWorld());
            m.put("map", t.options().containsKey("map"));
            list.add(m);
          }
        }
        return Map.of("templates", list);
      }
      case "plugins" -> {
        requireAdmin(admin);
        String name = Json.str(req, "server");
        ManagedServer s = mgr.get(name);
        if (s == null) {
          throw new UserException(I18n.tr("lobbybridge.server_gibt_es_nicht"));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", PluginBrowser.usesPlugins(s) ? "Plugins" : "Mods");
        m.put("files", mgr.plugins().installedPlugins(s.name));
        m.put("running", s.running);
        return m;
      }
      case "rules", "ruleset" -> {
        String name = Json.str(req, "server");
        ManagedServer s = mgr.get(name);
        if (s == null) {
          throw new UserException(I18n.tr("lobbybridge.server_gibt_es_nicht"));
        }
        if (!admin && !(p instanceof Player pl && mc.isOwner(pl.getUsername(), s.name))) {
          throw new UserException(I18n.tr("lobbybridge.nur_fuer_admins"));
        }
        var gr = mgr.gameRules();
        String who = p instanceof Player pl ? pl.getUsername() : "?";
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
          try {
            if (action.equals("ruleset")) {
              String what = Json.str(req, "what");
              String value = String.valueOf(req.get("value"));
              switch (what == null ? "" : what) {
                case "difficulty" -> gr.difficulty(s, value);
                case "time" -> gr.time(s, value);
                case "weather" -> gr.weather(s, value);
                default -> gr.set(s, what, value);
              }
              ModerationService t = tools;
              if (t != null) {
                t.audit.record(who, AuditLog.MENU, "gamerule", s.name, what + "=" + value);
              }
            }
            return (Object) gr.read(s);
          } catch (java.io.IOException e) {
            throw new UserException(e.getMessage());
          }
        }, mgr.executor());
      }
      case "pluginsearch" -> {
        requireAdmin(admin);
        String name = Json.str(req, "server");
        String q = Json.str(req, "query");
        if (q == null || q.isBlank()) {
          throw new UserException(I18n.tr("lobbybridge.suchbegriff_fehlt"));
        }
        return mgr.plugins().pluginSearch(name, q.strip()).thenApply(hits -> {
          List<Object> out = new ArrayList<>();
          for (PluginBrowser.Hit h : hits) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("slug", h.slug());
            m.put("title", h.title());
            m.put("description", h.description());
            m.put("downloads", h.downloads());
            out.add(m);
          }
          return (Object) Map.of("hits", out);
        });
      }
      case "stats" -> {
        PlaytimeStats st = stats;
        if (st == null) {
          throw new UserException(I18n.tr("lobbybridge.statistik_ist_nicht_verfuegbar"));
        }
        if (admin && Boolean.TRUE.equals(req.get("full"))) {
          return st.summary();
        }
        GameStats gs = mgr.gameStats();
        if (gs != null) {
          return gs.board(boardCounter.getAndIncrement()); // Bestenliste in der Lobby wechselt durch
        }
        List<Object> top = new ArrayList<>();
        for (Map.Entry<String, Long> e : st.top(10)) {
          top.add(Map.of("name", e.getKey(), "seconds", e.getValue(), "text", PlaytimeStats.duration(e.getValue())));
        }
        return Map.of("top", top);
      }
      case "cmd" -> {
        List<String> args = new ArrayList<>();
        for (Object o : Json.arr(req.get("args"))) {
          args.add(String.valueOf(o));
        }
        if (args.isEmpty()) {
          throw new UserException(I18n.tr("lobbybridge.leerer_befehl"));
        }
        if (p instanceof Player) {
          McCommand.VIA.set(AuditLog.MENU);
        }
        try {
          mc.dispatch(p, args.toArray(String[]::new)); // prüft Rechte selbst
        } finally {
          McCommand.VIA.remove();
        }
        return null;
      }
      case "moderation" -> {
        requireStaff(p);
        return moderationData(p, admin, Boolean.TRUE.equals(req.get("full")));
      }
      case "history" -> {
        requireStaff(p);
        String name = Json.str(req, "name");
        if (name == null || !McCommand.PLAYER_NAME.matcher(name).matches()) {
          throw new UserException(I18n.tr("lobbybridge.ungueltiger_spielername"));
        }
        return historyData(name, p instanceof Player);
      }
      case "audit" -> {
        requireAdmin(admin);
        ModerationService t = requireTools();
        int limit = req.get("limit") instanceof Number n ? Math.max(1, Math.min(500, n.intValue())) : 100;
        long before = req.get("before") instanceof Number n ? n.longValue() : 0;
        List<Object> out = new ArrayList<>();
        List<AuditLog.Entry> list = t.audit.query(Json.str(req, "q"), Json.str(req, "via"), before, limit + 1);
        for (AuditLog.Entry e : list.subList(0, Math.min(limit, list.size()))) {
          Map<String, Object> m = e.toJson();
          m.put("time", t.date(e.t()));
          out.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entries", out);
        m.put("more", list.size() > limit);
        return m;
      }
      case "parkour" -> {
        // Lobby meldet eine Bestzeit; nur neue Strecken-Rekorde gehen nach Discord
        if (!(p instanceof Player pl)) {
          throw new UserException(I18n.tr("lobbybridge.nur_aus_lobby"));
        }
        String course = Json.str(req, "course");
        long ms = req.get("ms") instanceof Number n ? n.longValue() : -1;
        if (course == null || course.length() > 32 || ms <= 0) {
          throw new UserException(I18n.tr("lobbybridge.ungueltige_parkour_meldung"));
        }
        if (Boolean.TRUE.equals(req.get("record"))) {
          ModerationService t = tools;
          if (t != null) {
            t.parkourRecord(pl.getUsername(), course, ms);
          }
        }
        return Map.of("ok", true);
      }
      default -> throw new UserException(I18n.tr("lobbybridge.unbekannte_aktion", "action", action));
    }
  }

  public void setStats(PlaytimeStats s) {
    this.stats = s;
  }

  private int onlineCount() {
    return mgr.onlinePlayers();
  }

  public void setMap(LiveMap m) {
    this.map = m;
  }

  public void setTools(ModerationService t) {
    this.tools = t;
  }

  private ModerationService requireTools() {
    ModerationService t = tools;
    if (t == null) {
      throw new UserException(I18n.tr("lobbybridge.moderation_ist_nicht_verfuegbar"));
    }
    return t;
  }

  private void requireStaff(CommandSource src) {
    if (!mc.isStaff(src)) {
      throw new UserException(I18n.tr("lobbybridge.nur_fuer_admins_und_moderatoren"));
    }
  }

  private Map<String, Object> maintJson(NetworkState.Maint mt) {
    Map<String, Object> m = new LinkedHashMap<>();
    ModerationService t = tools;
    m.put("until", mt.until());
    m.put("untilText", t == null ? "" : t.until(mt.until()));
    if (mt.reason() != null) {
      m.put("reason", mt.reason());
    }
    m.put("by", mt.by());
    return m;
  }

  private Map<String, Object> punishmentJson(ModerationStore.Punishment x, long now, ModerationService t) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", x.id);
    m.put("type", x.type);
    m.put("label", ModerationStore.typeLabel(x.type));
    m.put("name", x.name);
    if (x.reason != null) {
      m.put("reason", x.reason);
    }
    m.put("by", x.by);
    m.put("at", x.at);
    m.put("time", t.date(x.at));
    if (ModerationStore.BAN.equals(x.type) || ModerationStore.MUTE.equals(x.type)) {
      m.put("until", x.until);
      m.put("duration", x.permanent() ? I18n.tr("common.permanent") : ModerationStore.formatDuration(x.until - x.at));
      m.put("active", x.isActive(now));
      if (x.isActive(now)) {
        m.put("remaining", ModerationStore.remaining(x, now));
      }
    }
    if (x.liftedAt != 0) {
      m.put("liftedBy", x.liftedBy);
    }
    if (x.server != null) {
      m.put("server", x.server);
    }
    return m;
  }

  private Map<String, Object> moderationData(CommandSource src, boolean admin, boolean full) {
    ModerationService t = requireTools();
    long now = System.currentTimeMillis();
    // Antworten an die Lobby müssen klein bleiben (Plugin-Message-Limit)
    int cap = src instanceof Player ? 28 : 200;
    List<Object> online = new ArrayList<>();
    for (Player pl : mgr.onlinePlayerList()) {
      if (online.size() >= (src instanceof Player ? 36 : 500)) {
        break;
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", pl.getUsername());
      pl.getCurrentServer().ifPresent(c -> m.put("server", c.getServerInfo().getName()));
      m.put("staff", mc.isStaff(pl));
      if (t.activeMute(pl) != null) {
        m.put("muted", true);
      }
      online.add(m);
    }
    List<Object> active = new ArrayList<>();
    for (ModerationStore.Punishment x : t.mod.activeAll(now)) {
      if (active.size() >= cap) {
        break;
      }
      active.add(punishmentJson(x, now, t));
    }
    List<Object> reports = new ArrayList<>();
    for (ModerationStore.Report r : full ? t.mod.recentReports(cap) : t.mod.openReports()) {
      if (reports.size() >= cap) {
        break;
      }
      Map<String, Object> m = r.toJson();
      m.put("time", t.date(r.at));
      m.put("open", r.open());
      reports.add(m);
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("online", online);
    out.put("active", active);
    out.put("reports", reports);
    out.put("openReports", t.mod.openReports().size());
    if (admin) {
      out.put("team", t.mod.mods());
    }
    if (full) {
      List<Object> recent = new ArrayList<>();
      for (ModerationStore.Punishment x : t.mod.recent(50)) {
        recent.add(punishmentJson(x, now, t));
      }
      out.put("recent", recent);
    }
    Map<String, Object> mt = new LinkedHashMap<>();
    NetworkState.Maint net = state.maintenance(null);
    if (net != null) {
      mt.put("network", maintJson(net));
    }
    Map<String, Object> srv = new LinkedHashMap<>();
    state.serverMaintenance().forEach((k, v) -> srv.put(k, maintJson(v)));
    mt.put("servers", srv);
    out.put("maintenance", mt);
    return out;
  }

  private Map<String, Object> historyData(String name, boolean small) {
    ModerationService t = requireTools();
    long now = System.currentTimeMillis();
    Optional<Player> online = mgr.onlinePlayerList().stream().filter(x -> x.getUsername().equalsIgnoreCase(name)).findFirst();
    String display = online.map(Player::getUsername).orElse(t.mod.displayName(name));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("name", display);
    out.put("online", online.isPresent());
    online.flatMap(Player::getCurrentServer).ifPresent(c -> out.put("server", c.getServerInfo().getName()));
    out.put("staff", mc.isStaffName(display));
    out.put("known", t.mod.uuidOf(display) != null || online.isPresent());
    ModerationStore.Punishment ban = t.mod.active(ModerationStore.BAN, null, display, now);
    ModerationStore.Punishment mute = t.mod.active(ModerationStore.MUTE, null, display, now);
    if (ban != null) {
      out.put("ban", punishmentJson(ban, now, t));
    }
    if (mute != null) {
      out.put("mute", punishmentJson(mute, now, t));
    }
    List<Object> entries = new ArrayList<>();
    for (ModerationStore.Punishment x : t.mod.history(display)) {
      if (entries.size() >= (small ? 20 : 200)) {
        break;
      }
      entries.add(punishmentJson(x, now, t));
    }
    out.put("entries", entries);
    return out;
  }

  public void setSetup(SetupAssistant s) {
    this.setup = s;
  }

  /** Ereignis an die Lobby dieses Spielers (z. B. "setup" → Assistent öffnen). */
  public void pushEvent(Player p, String event) {
    p.getCurrentServer().ifPresent(conn -> {
      if (conn.getServerInfo().getName().equals(mgr.settings().lobbyServer())) {
        conn.sendPluginMessage(CHANNEL, Json.write(Map.of("event", event, "lang", Languages.of(p),
            "langDefault", I18n.defaultLanguage()))
            .getBytes(StandardCharsets.UTF_8));
      }
    });
  }

  /** Lobby soll die Infos dieses Spielers neu holen (z. B. nach einem Mute). */
  public void pushRefresh(Player p) {
    p.getCurrentServer().ifPresent(conn -> {
      if (conn.getServerInfo().getName().equals(mgr.settings().lobbyServer())) {
        conn.sendPluginMessage(CHANNEL, Json.write(Map.of("event", "refresh", "lang", Languages.of(p),
            "langDefault", I18n.defaultLanguage())).getBytes(StandardCharsets.UTF_8));
      }
    });
  }

  private static void requireAdmin(boolean admin) {
    if (!admin) {
      throw new UserException(I18n.tr("lobbybridge.nur_fuer_admins"));
    }
  }
}
