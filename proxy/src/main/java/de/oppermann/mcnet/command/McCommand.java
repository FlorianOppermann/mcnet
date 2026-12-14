package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebAccounts;
import de.oppermann.mcnet.web.WebCommandSource;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** /mc – alle Befehle des Netzwerks. */
public final class McCommand implements SimpleCommand {
  private final TabCompletion completion = new TabCompletion(this);

  private final CommandHelp helpText = new CommandHelp(this);

  static final List<String> PUBLIC_SUBS = List.of("list", "join", "info", "lobby", "types", "help", "link",
      "stats", "access", "report");
  static final List<String> STAFF_SUBS = List.of("ban", "unban", "mute", "unmute", "kick", "warn",
      "history", "reports");
  static final List<String> ADMIN_SUBS = List.of("create", "wizard", "start", "stop",
      "delete", "logs", "whitelist", "admins", "settings", "set", "motd", "op", "chat", "discord",
      "template", "clone", "reset", "map", "plugins", "restart", "always", "web", "nodes", "access", "creators",
      "move", "update", "maintenance", "team", "log", "livemap", "setup", "pregen", "backup", "backups", "packs", "modpack", "rules");
  static final Set<String> NAME_SUBS = Set.of("join", "start", "stop", "delete", "logs", "info",
      "clone", "reset", "map", "plugins", "restart", "always", "access", "move", "update", "maintenance", "pregen",
      "backup", "rules");
  public static final List<String> VERSION_HINTS =
      List.of("latest", "26.3", "26.1", "1.21.4", "1.21.1", "1.20.1", "1.19.2", "1.16.5");
  /** Java-Namen und Bedrock-Namen mit Floodgate-Präfix ("."). */
  public static final java.util.regex.Pattern PLAYER_NAME = java.util.regex.Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");

  final ProxyServer proxy;
  final ServerManager mgr;
  final NetworkState state;
  final Settings baseSettings;
  final Map<java.util.UUID, CreateWizard.Draft> drafts = new java.util.concurrent.ConcurrentHashMap<>();

  // Befehlsgruppen – jede kümmert sich um einen Bereich von /mc
  private final ServerCommands serverCommands;
  private final ServerAdminCommands serverAdmin;
  private final BackupCommands backupCommands;
  private final NetworkCommands network;
  private final MapCommands mapCommands;
  final StatsCommands statsCommands;

  volatile LiveMap mapRef;

  /** Für Rechte-Prüfungen: wurde in diesem dispatch etwas verweigert? */
  private static final ThreadLocal<boolean[]> DENIED = new ThreadLocal<>();

  /** Herkunft für das Protokoll (z. B. "Lobby-Menü"), gesetzt von der LobbyBridge. */
  public static final ThreadLocal<String> VIA = new ThreadLocal<>();

  private volatile ModerationService toolsRef;

  private volatile AuditLog auditRef;

  volatile PlaytimeStats stats;

  volatile WebAccounts webAccounts;

  volatile String webUrl;

  volatile SetupAssistant setup;

  volatile LobbyBridge lobbyBridge;

  volatile DiscordBot discordRef;

  public McCommand(ProxyServer proxy, ServerManager mgr, NetworkState state, Settings baseSettings) {
    this.proxy = proxy;
    this.mgr = mgr;
    this.state = state;
    this.baseSettings = baseSettings;
    this.serverCommands = new ServerCommands(this);
    this.serverAdmin = new ServerAdminCommands(this);
    this.backupCommands = new BackupCommands(this);
    this.network = new NetworkCommands(this);
    this.mapCommands = new MapCommands(this);
    this.statsCommands = new StatsCommands(this);
  }

  // ---------------------------------------------------------------- dispatch

  @Override
  public void execute(Invocation inv) {
    dispatch(inv.source(), inv.arguments());
  }

  /** Führt /mc mit diesen Argumenten aus (auch für Aktionen aus der Lobby-GUI) – Texte in der Sprache des Absenders. */
  public void dispatch(CommandSource src, String[] a) {
    Languages.run(src, () -> dispatchInLanguage(src, a));
  }

  private void dispatchInLanguage(CommandSource src, String[] a) {
    String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
    boolean[] denied = {false};
    boolean[] outer = DENIED.get();
    DENIED.set(denied);
    boolean ok = false;
    try {
      switch (sub) {
        case "list", "ls" -> serverCommands.list(src);
        case "join", "go", "connect" -> serverCommands.join(src, a);
        case "info" -> serverCommands.info(src, a);
        case "lobby", "hub" -> serverCommands.lobby(src);
        case "types" -> serverCommands.types(src);
        case "create", "new" -> {
          if (isAdmin(src) || (src instanceof Player cp && state.isCreator(cp.getUsername()))) {
            serverCommands.create(src, a);
          } else {
            requireAdmin(src);
          }
        }
        case "start" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.start(src, a);
          }
        }
        case "stop" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.stop(src, a);
          }
        }
        case "delete", "rm", "remove" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.delete(src, a);
          }
        }
        case "logs" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.logs(src, a);
          }
        }
        case "log" -> {
          // /mc log <server> = Server-Logs (wie früher), sonst das Protokoll
          if (a.length > 1 && mgr.get(a[1].toLowerCase(Locale.ROOT)) != null) {
            if (ownerOrAdmin(src, a)) {
              serverCommands.logs(src, a);
            }
          } else if (requireAdmin(src)) {
            tools().auditView(src, a);
          }
        }
        case "protokoll", "audit" -> {
          if (requireAdmin(src)) {
            tools().auditView(src, a);
          }
        }
        case "maintenance", "wartung" -> {
          if (requireAdmin(src)) {
            tools().maintenance(src, a);
          }
        }
        case "livemap", "karte" -> {
          if (requireAdmin(src)) {
            mapCommands.liveMap(src, a);
          }
        }
        case "team", "moderators", "moderatoren" -> {
          if (requireAdmin(src)) {
            tools().mods(src, a);
          }
        }
        case "ban", "mute", "kick", "warn" -> {
          if (requireStaff(src)) {
            tools().punish(src, sub, a);
          }
        }
        case "unban", "unmute" -> {
          if (requireStaff(src)) {
            tools().lift(src, sub.equals("unban") ? ModerationStore.BAN : ModerationStore.MUTE, a);
          }
        }
        case "history", "verlauf" -> {
          if (requireStaff(src)) {
            tools().history(src, a);
          }
        }
        case "reports" -> {
          if (requireStaff(src)) {
            tools().reports(src, a);
          }
        }
        case "report", "melden" -> tools().report(src, a);
        case "whitelist", "wl" -> {
          if (requireAdmin(src)) {
            network.whitelist(src, a);
          }
        }
        case "admins", "admin" -> {
          if (requireAdmin(src)) {
            network.admins(src, a);
          }
        }
        case "settings" -> {
          if (requireAdmin(src)) {
            network.showSettings(src);
          }
        }
        case "set" -> {
          if (requireAdmin(src)) {
            network.set(src, a);
          }
        }
        case "motd" -> {
          if (requireAdmin(src)) {
            network.motd(src, a);
          }
        }
        case "op" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.op(src, a);
          }
        }
        case "wizard" -> {
          if (requireAdmin(src)) {
            serverCommands.wizard(src, a);
          }
        }
        case "chat" -> {
          if (requireAdmin(src)) {
            network.chat(src, a);
          }
        }
        case "discord" -> {
          if (requireAdmin(src)) {
            network.discord(src, a);
          }
        }
        case "template", "templates", "vorlage" -> {
          if (requireAdmin(src)) {
            serverAdmin.template(src, a);
          }
        }
        case "clone" -> {
          if (requireAdmin(src)) {
            serverAdmin.cloneCmd(src, a);
          }
        }
        case "reset" -> {
          if (requireAdmin(src)) {
            serverAdmin.reset(src, a);
          }
        }
        case "map" -> {
          if (requireAdmin(src)) {
            serverAdmin.mapCmd(src, a);
          }
        }
        case "plugins", "mods" -> {
          if (requireAdmin(src)) {
            serverAdmin.plugins(src, a);
          }
        }
        case "restart" -> {
          if (ownerOrAdmin(src, a)) {
            serverAdmin.restartCmd(src, a);
          }
        }
        case "rules", "regeln", "gamerules" -> {
          if (ownerOrAdmin(src, a)) {
            serverAdmin.rules(src, a);
          }
        }
        case "always" -> {
          if (requireAdmin(src)) {
            serverAdmin.always(src, a);
          }
        }
        case "pregen", "vorgenerieren" -> {
          if (requireAdmin(src)) {
            serverAdmin.pregen(src, a);
          }
        }
        case "link" -> network.link(src);
        case "stats", "stat", "zeit" -> statsCommands.statsCmd(src, a);
        case "access", "zugang" -> {
          if (ownerOrAdmin(src, a)) {
            serverCommands.access(src, a);
          }
        }
        case "creators", "creator" -> {
          if (requireAdmin(src)) {
            serverCommands.creators(src, a);
          }
        }
        case "move", "umzug" -> {
          if (requireAdmin(src)) {
            serverAdmin.move(src, a);
          }
        }
        case "update", "updates" -> {
          if (requireAdmin(src)) {
            serverAdmin.update(src, a);
          }
        }
        case "web", "dashboard" -> {
          if (requireAdmin(src)) {
            network.web(src, a);
          }
        }
        case "setup", "einrichtung" -> {
          if (requireAdmin(src)) {
            network.setupCmd(src, a);
          }
        }
        case "backup", "sicherung" -> {
          if (requireAdmin(src)) {
            backupCommands.backup(src, a);
          }
        }
        case "backups", "sicherungen" -> {
          if (requireAdmin(src)) {
            backupCommands.backups(src, a);
          }
        }
        case "modpack", "clientpack" -> {
          ModpackCreator mp = mgr.modpacks();
          String n = CommandSupport.arg(a, 1, I18n.tr("mccommand.mc_modpack")).toLowerCase(Locale.ROOT);
          if (mp == null || mgr.get(n) == null || !mp.exists(n)) {
            throw new UserException(I18n.tr("mccommand.fuer_gibt_es_kein_eigenes", "n", n));
          }
          try {
            ModpackCreator.Manifest m = mp.get(n);
            String link = mp.export().link(m);
            src.sendRichMessage(link == null ? Msg.info(I18n.tr("mccommand.modpack_von_ist_noch_nicht", "n", n))
                : Msg.info(I18n.tr("mccommand.v_client_pack_herunterladen_in", "name", Msg.esc(m.name), "version", m.version, "ModpackCreator", ModpackCreator.label(m.loader), "mcVersion", m.mcVersion, "link", link)));
          } catch (java.io.IOException e) {
            throw new UserException(e.getMessage());
          }
        }
        case "packs", "pakete", "pack-catalog" -> {
          if (requireAdmin(src)) {
            serverAdmin.packs(src, a);
          }
        }
        case "nodes", "node", "knoten" -> {
          if (requireAdmin(src)) {
            network.nodes(src, a);
          }
        }
        default -> helpText.help(src);
      }
      ok = true;
    } catch (UserException e) {
      src.sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
    } finally {
      if (outer == null) {
        DENIED.remove();
      } else {
        DENIED.set(outer);
      }
    }
    if (ok && !denied[0]) {
      auditCommand(src, sub, a);
    }
  }

  // ---------------------------------------------------------------- Live-Karte

  public void setMap(LiveMap m) {
    this.mapRef = m;
  }

  LiveMap map() {
    LiveMap m = mapRef;
    if (m == null) {
      throw new UserException(I18n.tr("mccommand.live_karte_ist_aus_mcnet"));
    }
    return m;
  }

  // ---------------------------------------------------------------- Protokoll & Team

  private static void markDenied() {
    boolean[] d = DENIED.get();
    if (d != null) {
      d[0] = true;
    }
  }

  public void setTools(ModerationService t) {
    this.toolsRef = t;
    this.auditRef = t.audit;
  }

  ModerationService tools() {
    ModerationService t = toolsRef;
    if (t == null) {
      throw new UserException(I18n.tr("mccommand.moderation_ist_nicht_initialisiert"));
    }
    return t;
  }

  /** Moderator (aber nicht zwingend Admin)? */
  boolean isMod(CommandSource src) {
    ModerationService t = toolsRef;
    return src instanceof Player p && t != null && t.mod.isMod(p.getUsername());
  }

  /** Admins und Moderatoren. */
  public boolean isStaff(CommandSource src) {
    return isAdmin(src) || isMod(src);
  }

  public boolean isStaffName(String name) {
    ModerationService t = toolsRef;
    return isAdminName(name) || (t != null && t.mod.isMod(name));
  }

  private boolean requireStaff(CommandSource src) {
    if (isStaff(src)) {
      return true;
    }
    markDenied();
    src.sendRichMessage(Msg.error(I18n.tr("mccommand.duerfen_nur_admins_und_moderatoren")));
    return false;
  }

  static String via(CommandSource src) {
    if (src instanceof WebCommandSource) {
      return AuditLog.WEB;
    }
    if (src instanceof Player) {
      String v = VIA.get();
      return v == null ? AuditLog.GAME : v;
    }
    return AuditLog.CONSOLE;
  }

  /** Schreibt einen Eintrag ins Protokoll (direkt, z. B. aus dem Dashboard). */
  void audit(CommandSource src, String action, String target, String detail) {
    AuditLog log = auditRef;
    if (log != null) {
      log.record(CommandSupport.who(src), via(src), action, target, detail);
    }
  }

  /** Nur ändernde Befehle landen im Protokoll – Anzeigen und Listen nicht. */
  private void auditCommand(CommandSource src, String sub, String[] a) {
    String[] e = auditEntry(sub, a);
    if (e != null) {
      audit(src, e[0], e[1], e[2]);
    }
  }

  /** [Aktion, Ziel, Details] oder null. */
  public static String[] auditEntry(String sub, String[] a) {
    String a1 = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : null;
    switch (sub) {
      case "create", "new" -> {
        return new String[] {"create", a1, CommandSupport.joinFrom(a, 2)};
      }
      case "start", "stop", "restart", "always", "op", "map", "clone", "move", "umzug" -> {
        return new String[] {sub.equals("umzug") ? "move" : sub, a1, CommandSupport.joinFrom(a, 2)};
      }
      case "delete", "rm", "remove", "reset" -> {
        return CommandSupport.has(a, 2, "confirm") ? new String[] {sub.equals("reset") ? "reset" : "delete", a1, null} : null;
      }
      case "pregen", "vorgenerieren" -> {
        return CommandSupport.has(a, 2, "stop") ? new String[] {"pregen stop", a1, null} : null;
      }
      case "backup", "sicherung" -> {
        if (CommandSupport.has(a, 2, "restore", "einspielen")) {
          return a.length > 4 && a[4].equalsIgnoreCase("confirm") ? new String[] {"backup restore", a1, a[3]} : null;
        }
        if (CommandSupport.has(a, 2, "auto")) {
          return new String[] {"backup auto", a1, a.length > 3 ? a[3] : null};
        }
        return a.length <= 2 || CommandSupport.has(a, 2, "now", "jetzt") ? new String[] {"backup", a1, null} : null;
      }
      case "packs", "pakete" -> {
        if (CommandSupport.has(a, 1, "create", "neu", "delete", "löschen")) {
          return new String[] {"packs " + a1, null, CommandSupport.joinFrom(a, 2)};
        }
        return CommandSupport.has(a, 2, "on", "off") ? new String[] {"packs " + a[2].toLowerCase(Locale.ROOT), a1,
            a.length > 3 ? a[3] : null} : null;
      }
      case "backups", "sicherungen" -> {
        return CommandSupport.has(a, 1, "schedule", "zeitplan", "node", "knoten", "ort", "now", "jetzt")
            ? new String[] {"backups " + a1, null, a.length > 2 ? a[2] : null} : null;
      }
      case "update", "updates" -> {
        return CommandSupport.has(a, 2, "confirm") ? new String[] {"update", a1, null} : null;
      }
      case "plugins", "mods" -> {
        return CommandSupport.has(a, 2, "add", "remove") ? new String[] {"plugins " + a[2].toLowerCase(Locale.ROOT), a1, CommandSupport.joinFrom(a, 3)} : null;
      }
      case "access", "zugang" -> {
        return a.length > 2 ? new String[] {"access " + a[2].toLowerCase(Locale.ROOT), a1, CommandSupport.joinFrom(a, 3)} : null;
      }
      case "whitelist", "wl", "admins", "admin", "creators", "creator", "team", "moderators", "moderatoren",
          "template", "templates", "vorlage", "nodes", "node", "knoten", "discord" -> {
        if (a1 == null || a1.equals("list") || a1.equals("status")) {
          return null;
        }
        String base = switch (sub) {
          case "wl" -> "whitelist";
          case "admin" -> "admins";
          case "creator" -> "creators";
          case "moderators", "moderatoren" -> "team";
          case "templates", "vorlage" -> "template";
          case "node", "knoten" -> "nodes";
          default -> sub;
        };
        return new String[] {base + " " + a1, a.length > 2 ? a[2] : null, CommandSupport.joinFrom(a, 3)};
      }
      case "chat" -> {
        return CommandSupport.has(a, 1, "on", "off") ? new String[] {"chat " + a1, a.length > 2 ? a[2] : null, null} : null;
      }
      case "setup", "einrichtung" -> {
        return CommandSupport.has(a, 1, "reset", "hide", "show") ? new String[] {"setup " + a1, null, null} : null;
      }
      case "web", "dashboard" -> {
        if (a1 == null) {
          return new String[] {"web code", null, null};
        }
        return a1.equals("remove") ? new String[] {"web remove", a.length > 2 ? a[2] : null, null} : null;
      }
      case "set" -> {
        return new String[] {"set " + a1, null, CommandSupport.joinFrom(a, 2)};
      }
      case "motd" -> {
        return new String[] {"motd", null, CommandSupport.joinFrom(a, 1)};
      }
      case "maintenance", "wartung" -> {
        if (a1 == null || a1.equals("status") || a1.equals("list")) {
          return null;
        }
        boolean net = a1.equals("on") || a1.equals("off") || a1.equals("an") || a1.equals("aus");
        String op = net ? a1 : a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "?";
        op = op.equals("an") ? "on" : op.equals("aus") ? "off" : op;
        return new String[] {"maintenance " + op, net ? "Netzwerk" : a1, CommandSupport.joinFrom(a, net ? 2 : 3)};
      }
      case "ban", "mute", "kick", "warn", "unban", "unmute" -> {
        return new String[] {sub, a.length > 1 ? a[1] : null, CommandSupport.joinFrom(a, 2)};
      }
      case "reports" -> {
        return CommandSupport.has(a, 1, "close", "done", "erledigt") ? new String[] {"report close", a.length > 2 ? "#" + a[2] : null, CommandSupport.joinFrom(a, 3)} : null;
      }
      case "report", "melden" -> {
        return new String[] {"report", a.length > 1 ? a[1] : null, CommandSupport.joinFrom(a, 2)};
      }
      case "livemap", "karte" -> {
        return CommandSupport.has(a, 2, "on", "off", "render") ? new String[] {"livemap " + a[2].toLowerCase(Locale.ROOT), a1, null} : null;
      }
      default -> {
        return null;
      }
    }
  }

  /** Admin per Name (für Discord-Verknüpfungen). */
  public boolean isAdminName(String name) {
    Settings cfg = mgr.settings();
    return cfg.everyoneIsAdmin() || cfg.admins().contains(name.toLowerCase(Locale.ROOT))
        || state.isExtraAdmin(name);
  }

  public boolean isAdmin(CommandSource src) {
    if (!(src instanceof Player p)) {
      return true; // Konsole
    }
    Settings cfg = mgr.settings();
    return cfg.everyoneIsAdmin()
        || cfg.admins().contains(p.getUsername().toLowerCase(Locale.ROOT))
        || state.isExtraAdmin(p.getUsername())
        || p.hasPermission("mcnet.admin");
  }

  /** Admins dürfen alles; Spieler nur bei ihren eigenen Spieler-Servern (a[1] = Server). */
  private boolean ownerOrAdmin(CommandSource src, String[] a) {
    if (isAdmin(src)) {
      return true;
    }
    if (src instanceof Player p && a.length > 1 && isOwner(p.getUsername(), a[1].toLowerCase(Locale.ROOT))) {
      return true;
    }
    markDenied();
    src.sendRichMessage(Msg.error(I18n.tr("mccommand.duerfen_nur_admins_oder_besitzer")));
    return false;
  }

  /** Gehört der Spieler-Server diesem Spieler? */
  public boolean isOwner(String player, String server) {
    ManagedServer s = mgr.get(server);
    return s != null && s.owner != null && s.owner.equalsIgnoreCase(player) && state.hasAccessEntry(s.name);
  }

  /** Darf der Spieler auf diesen Server? (Private Spieler-Server: Besitzer, Eingeladene, Admins.) */
  public boolean canAccess(Player p, String server) {
    if (!state.isPrivate(server) || isAdmin(p)) {
      return true;
    }
    return isOwner(p.getUsername(), server) || state.isMember(server, p.getUsername());
  }

  boolean requireAdmin(CommandSource src) {
    if (isAdmin(src)) {
      return true;
    }
    markDenied();
    src.sendRichMessage(Msg.error(I18n.tr("mccommand.duerfen_nur_admins_mcnet_admins")));
    return false;
  }

  // ---------------------------------------------------------------- Dienste (werden beim Start gesetzt)

  public void setStats(PlaytimeStats s) {
    this.stats = s;
  }

  public String webUrl() {
    return webUrl;
  }

  public void setSetup(SetupAssistant s, LobbyBridge bridge) {
    this.setup = s;
    this.lobbyBridge = bridge;
  }

  public void setWeb(WebAccounts accounts, String url) {
    this.webAccounts = accounts;
    this.webUrl = url;
  }

  public void setDiscord(DiscordBot d) {
    this.discordRef = d;
  }

  // ---------------------------------------------------------------- Tab-Vervollständigung, Kurzbefehle

  @Override
  public List<String> suggest(Invocation inv) {
    return I18n.with(Languages.of(inv.source()), () -> completion.suggest(inv));
  }

  /**
   * Kurzbefehle wie /ban, /mute, /report → /mc ban …
   * Ohne Rechte meldet Velocity den Befehl als "nicht vorhanden" und reicht ihn an den
   * Server weiter – dort funktioniert dann z. B. das normale /kick eines Spieler-Servers.
   */
  public SimpleCommand shortcut(String sub, boolean staffOnly) {
    McCommand self = this;
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        String[] args = inv.arguments();
        String[] full = new String[args.length + 1];
        full[0] = sub;
        System.arraycopy(args, 0, full, 1, args.length);
        self.dispatch(inv.source(), full);
      }

      @Override
      public boolean hasPermission(Invocation inv) {
        return !staffOnly || self.isStaff(inv.source());
      }

      @Override
      public List<String> suggest(Invocation inv) {
        String[] args = inv.arguments();
        String[] full = new String[Math.max(1, args.length) + 1];
        full[0] = sub;
        if (args.length == 0) {
          full[1] = "";
        } else {
          System.arraycopy(args, 0, full, 1, args.length);
        }
        return staffOnly ? self.completion().suggestModeration(sub, full)
            : full.length == 2 ? CommandSupport.filter(self.completion().onlineNames(), full[1]) : List.of();
      }
    };
  }

  /** /lobby und /hub. */
  public static final class LobbyCommand implements SimpleCommand {
    private final McCommand parent;

    public LobbyCommand(McCommand parent) {
      this.parent = parent;
    }

    @Override
    public void execute(Invocation inv) {
      try {
        parent.serverCommands().lobby(inv.source());
      } catch (UserException e) {
        inv.source().sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
      }
    }
  }

  public StatsCommands statsCommands() {
    return statsCommands;
  }

  BackupCommands backupCommands() {
    return backupCommands;
  }

  ServerAdminCommands serverAdmin() {
    return serverAdmin;
  }

  ServerCommands serverCommands() {
    return serverCommands;
  }

  NetworkCommands network() {
    return network;
  }

  public MapCommands mapCommands() {
    return mapCommands;
  }

  CommandHelp helpText() {
    return helpText;
  }

  TabCompletion completion() {
    return completion;
  }
}
