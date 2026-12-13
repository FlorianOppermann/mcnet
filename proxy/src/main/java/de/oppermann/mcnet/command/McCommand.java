package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.moderation.ModerationStore;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.HealthWatch;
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
import de.oppermann.mcnet.web.WebAccounts;
import de.oppermann.mcnet.web.WebCommandSource;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** /mc – alle Befehle des Netzwerks. */
public final class McCommand implements SimpleCommand {

  private static final List<String> PUBLIC_SUBS = List.of("list", "join", "info", "lobby", "types", "help", "link",
      "stats", "access", "report");
  private static final List<String> STAFF_SUBS = List.of("ban", "unban", "mute", "unmute", "kick", "warn",
      "history", "reports");
  private static final List<String> ADMIN_SUBS = List.of("create", "wizard", "start", "stop",
      "delete", "logs", "whitelist", "admins", "settings", "set", "motd", "op", "chat", "discord",
      "template", "clone", "reset", "map", "plugins", "restart", "always", "web", "nodes", "access", "creators",
      "move", "update", "maintenance", "team", "log", "livemap", "setup", "pregen", "backup", "backups", "packs", "modpack");
  private static final Set<String> NAME_SUBS = Set.of("join", "start", "stop", "delete", "logs", "info",
      "clone", "reset", "map", "plugins", "restart", "always", "access", "move", "update", "maintenance", "pregen",
      "backup");
  public static final List<String> VERSION_HINTS =
      List.of("latest", "26.3", "26.1", "1.21.4", "1.21.1", "1.20.1", "1.19.2", "1.16.5");
  /** Java-Namen und Bedrock-Namen mit Floodgate-Präfix ("."). */
  public static final java.util.regex.Pattern PLAYER_NAME = java.util.regex.Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");

  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;
  private final Settings baseSettings;
  private final Map<java.util.UUID, CreateWizard.Draft> drafts = new java.util.concurrent.ConcurrentHashMap<>();

  public McCommand(ProxyServer proxy, ServerManager mgr, NetworkState state, Settings baseSettings) {
    this.proxy = proxy;
    this.mgr = mgr;
    this.state = state;
    this.baseSettings = baseSettings;
  }

  // ---------------------------------------------------------------- dispatch

  @Override
  public void execute(Invocation inv) {
    dispatch(inv.source(), inv.arguments());
  }

  /** Führt /mc mit diesen Argumenten aus (auch für Aktionen aus der Lobby-GUI). */
  public void dispatch(CommandSource src, String[] a) {
    String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
    boolean[] denied = {false};
    boolean[] outer = DENIED.get();
    DENIED.set(denied);
    boolean ok = false;
    try {
      switch (sub) {
        case "list", "ls" -> list(src);
        case "join", "go", "connect" -> join(src, a);
        case "info" -> info(src, a);
        case "lobby", "hub" -> lobby(src);
        case "types" -> types(src);
        case "create", "new" -> {
          if (isAdmin(src) || (src instanceof Player cp && state.isCreator(cp.getUsername()))) {
            create(src, a);
          } else {
            requireAdmin(src);
          }
        }
        case "start" -> {
          if (ownerOrAdmin(src, a)) {
            start(src, a);
          }
        }
        case "stop" -> {
          if (ownerOrAdmin(src, a)) {
            stop(src, a);
          }
        }
        case "delete", "rm", "remove" -> {
          if (ownerOrAdmin(src, a)) {
            delete(src, a);
          }
        }
        case "logs" -> {
          if (ownerOrAdmin(src, a)) {
            logs(src, a);
          }
        }
        case "log" -> {
          // /mc log <server> = Server-Logs (wie früher), sonst das Protokoll
          if (a.length > 1 && mgr.get(a[1].toLowerCase(Locale.ROOT)) != null) {
            if (ownerOrAdmin(src, a)) {
              logs(src, a);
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
            liveMap(src, a);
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
            whitelist(src, a);
          }
        }
        case "admins", "admin" -> {
          if (requireAdmin(src)) {
            admins(src, a);
          }
        }
        case "settings" -> {
          if (requireAdmin(src)) {
            showSettings(src);
          }
        }
        case "set" -> {
          if (requireAdmin(src)) {
            set(src, a);
          }
        }
        case "motd" -> {
          if (requireAdmin(src)) {
            motd(src, a);
          }
        }
        case "op" -> {
          if (ownerOrAdmin(src, a)) {
            op(src, a);
          }
        }
        case "wizard" -> {
          if (requireAdmin(src)) {
            wizard(src, a);
          }
        }
        case "chat" -> {
          if (requireAdmin(src)) {
            chat(src, a);
          }
        }
        case "discord" -> {
          if (requireAdmin(src)) {
            discord(src, a);
          }
        }
        case "template", "templates", "vorlage" -> {
          if (requireAdmin(src)) {
            template(src, a);
          }
        }
        case "clone" -> {
          if (requireAdmin(src)) {
            cloneCmd(src, a);
          }
        }
        case "reset" -> {
          if (requireAdmin(src)) {
            reset(src, a);
          }
        }
        case "map" -> {
          if (requireAdmin(src)) {
            mapCmd(src, a);
          }
        }
        case "plugins", "mods" -> {
          if (requireAdmin(src)) {
            plugins(src, a);
          }
        }
        case "restart" -> {
          if (ownerOrAdmin(src, a)) {
            restartCmd(src, a);
          }
        }
        case "always" -> {
          if (requireAdmin(src)) {
            always(src, a);
          }
        }
        case "pregen", "vorgenerieren" -> {
          if (requireAdmin(src)) {
            pregen(src, a);
          }
        }
        case "link" -> link(src);
        case "stats", "stat", "zeit" -> stats(src, a);
        case "access", "zugang" -> {
          if (ownerOrAdmin(src, a)) {
            access(src, a);
          }
        }
        case "creators", "creator" -> {
          if (requireAdmin(src)) {
            creators(src, a);
          }
        }
        case "move", "umzug" -> {
          if (requireAdmin(src)) {
            move(src, a);
          }
        }
        case "update", "updates" -> {
          if (requireAdmin(src)) {
            update(src, a);
          }
        }
        case "web", "dashboard" -> {
          if (requireAdmin(src)) {
            web(src, a);
          }
        }
        case "setup", "einrichtung" -> {
          if (requireAdmin(src)) {
            setupCmd(src, a);
          }
        }
        case "backup", "sicherung" -> {
          if (requireAdmin(src)) {
            backup(src, a);
          }
        }
        case "backups", "sicherungen" -> {
          if (requireAdmin(src)) {
            backups(src, a);
          }
        }
        case "modpack", "clientpack" -> {
          ModpackCreator mp = mgr.modpacks();
          String n = arg(a, 1, "/mc modpack <server>").toLowerCase(Locale.ROOT);
          if (mp == null || mgr.get(n) == null || !mp.exists(n)) {
            throw new UserException("Für " + n + " gibt es kein eigenes Modpack – anlegen im Dashboard beim Server (Reiter „Modpack“).");
          }
          try {
            ModpackCreator.Manifest m = mp.get(n);
            String link = mp.link(m);
            src.sendRichMessage(link == null ? Msg.info("Modpack von " + n + " ist noch nicht übernommen (Dashboard → Übernehmen).")
                : Msg.info("<gold>" + Msg.esc(m.name) + "</gold> v" + m.version + " (" + ModpackCreator.label(m.loader) + " " + m.mcVersion
                    + ") – <click:open_url:'" + link + "'><aqua><u>Client-Pack herunterladen</u></aqua></click>"
                    + " <gray>(in Prism Launcher oder der Modrinth App importieren)</gray>"));
          } catch (java.io.IOException e) {
            throw new UserException(e.getMessage());
          }
        }
        case "packs", "pakete", "pack-catalog" -> {
          if (requireAdmin(src)) {
            packs(src, a);
          }
        }
        case "nodes", "node", "knoten" -> {
          if (requireAdmin(src)) {
            nodes(src, a);
          }
        }
        default -> help(src);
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

  private volatile LiveMap mapRef;

  public void setMap(LiveMap m) {
    this.mapRef = m;
  }

  private LiveMap map() {
    LiveMap m = mapRef;
    if (m == null) {
      throw new UserException("Die Live-Karte ist aus (MCNET_MAP_PORT=0).");
    }
    return m;
  }

  /** /mc livemap [server on|off|render] */
  private void liveMap(CommandSource src, String[] a) {
    LiveMap m = map();
    if (a.length < 3) {
      List<String> on = state.liveMaps();
      src.sendRichMessage(Msg.info("Live-Karte für: <white>" + (on.isEmpty() ? "–" : String.join(", ", on)) + "</white>"));
      String url = m.url();
      src.sendRichMessage(Msg.info("Adresse: " + (url == null ? "<gray>noch unbekannt (MCNET_MAP_URL setzen)</gray>"
          : "<click:open_url:'" + url + "'><aqua>" + url + "</aqua></click>")));
      src.sendRichMessage(Msg.info("Ändern: /mc livemap \\<server> on|off · neu malen: … render · prüfen: … info"));
      return;
    }
    String name = a[1].toLowerCase(Locale.ROOT);
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server '" + name + "' gibt es nicht.");
    }
    switch (a[2].toLowerCase(Locale.ROOT)) {
      case "on", "an" -> {
        if (!state.setLiveMap(name, true)) {
          src.sendRichMessage(Msg.info(name + " hat schon eine Live-Karte."));
          return;
        }
        src.sendRichMessage(Msg.ok("Live-Karte für " + name + " ist an. Sie wird jetzt im Hintergrund gemalt – "
            + "das dauert bei großen Welten eine Weile."));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok("Karte fertig: " + Msg.esc(done))));
      }
      case "off", "aus" -> {
        if (!state.setLiveMap(name, false)) {
          src.sendRichMessage(Msg.info(name + " hat keine Live-Karte."));
          return;
        }
        m.clear(name);
        src.sendRichMessage(Msg.ok("Live-Karte für " + name + " ist aus, der Zwischenspeicher gelöscht."));
      }
      case "info", "status" -> {
        src.sendRichMessage(Msg.info("Live-Karte " + name + " wird geprüft …"));
        java.util.concurrent.CompletableFuture.runAsync(() -> {
          for (String line : m.diagnose(s)) {
            src.sendRichMessage(Msg.info(Msg.esc(line)));
          }
        });
      }
      case "render", "neu" -> {
        if (!state.hasLiveMap(name)) {
          throw new UserException("Erst einschalten: /mc livemap " + name + " on");
        }
        m.clear(name);
        state.setLiveMap(name, true);
        src.sendRichMessage(Msg.ok("Karte von " + name + " wird komplett neu gemalt."));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok("Karte fertig: " + Msg.esc(done))));
      }
      default -> throw new UserException("on, off, render oder info?");
    }
  }

  /** /map – Link zur Karte; /map hide|show. Für alle Spieler. */
  public SimpleCommand mapCommand() {
    McCommand self = this;
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        CommandSource src = inv.source();
        String[] a = inv.arguments();
        LiveMap m = self.mapRef;
        if (m == null) {
          src.sendRichMessage(Msg.error("Die Live-Karte ist ausgeschaltet."));
          return;
        }
        String op = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (src instanceof Player p && (op.equals("hide") || op.equals("verstecken") || op.equals("show")
            || op.equals("zeigen"))) {
          boolean hide = op.equals("hide") || op.equals("verstecken");
          self.state.setMapHidden(p.getUsername(), hide);
          p.sendRichMessage(Msg.ok(hide ? "Du bist auf der Live-Karte jetzt unsichtbar. Zurück mit /map show."
              : "Du bist auf der Live-Karte wieder zu sehen."));
          return;
        }
        String url = m.url();
        List<String> on = self.state.liveMaps();
        if (url == null || on.isEmpty()) {
          src.sendRichMessage(Msg.info(on.isEmpty() ? "Noch hat kein Server eine Live-Karte."
              : "Die Adresse der Karte ist noch nicht eingerichtet."));
          return;
        }
        String here = src instanceof Player p ? p.getCurrentServer().map(c -> c.getServerInfo().getName())
            .filter(on::contains).orElse(null) : null;
        String link = url + (here == null ? "" : "#" + here);
        src.sendRichMessage(Msg.info("Live-Karte: <click:open_url:'" + link + "'><aqua><u>" + Msg.esc(link)
            + "</u></aqua></click>"));
        src.sendRichMessage(Msg.info("<gray>Karten für: " + String.join(", ", on)
            + (src instanceof Player p && self.state.mapHidden(p.getUsername()) ? " · du bist versteckt (/map show)"
                : " · /map hide versteckt dich") + "</gray>"));
      }

      @Override
      public List<String> suggest(Invocation inv) {
        return inv.arguments().length <= 1 ? filter(List.of("hide", "show"),
            inv.arguments().length == 0 ? "" : inv.arguments()[0]) : List.of();
      }
    };
  }

  // ---------------------------------------------------------------- Protokoll & Team

  /** Für Rechte-Prüfungen: wurde in diesem dispatch etwas verweigert? */
  private static final ThreadLocal<boolean[]> DENIED = new ThreadLocal<>();
  /** Herkunft für das Protokoll (z. B. "Lobby-Menü"), gesetzt von der LobbyBridge. */
  public static final ThreadLocal<String> VIA = new ThreadLocal<>();

  private static void markDenied() {
    boolean[] d = DENIED.get();
    if (d != null) {
      d[0] = true;
    }
  }

  private volatile ModerationService toolsRef;
  private volatile AuditLog auditRef;

  public void setTools(ModerationService t) {
    this.toolsRef = t;
    this.auditRef = t.audit;
  }

  ModerationService tools() {
    ModerationService t = toolsRef;
    if (t == null) {
      throw new UserException("Moderation ist nicht initialisiert.");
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
    src.sendRichMessage(Msg.error("Das dürfen nur Admins und Moderatoren."));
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
      log.record(who(src), via(src), action, target, detail);
    }
  }

  private static String join(String[] a, int from) {
    return a.length <= from ? null : String.join(" ", java.util.Arrays.copyOfRange(a, from, a.length));
  }

  private static boolean has(String[] a, int i, String... values) {
    if (a.length <= i) {
      return false;
    }
    for (String v : values) {
      if (a[i].equalsIgnoreCase(v)) {
        return true;
      }
    }
    return false;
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
        return new String[] {"create", a1, join(a, 2)};
      }
      case "start", "stop", "restart", "always", "op", "map", "clone", "move", "umzug" -> {
        return new String[] {sub.equals("umzug") ? "move" : sub, a1, join(a, 2)};
      }
      case "delete", "rm", "remove", "reset" -> {
        return has(a, 2, "confirm") ? new String[] {sub.equals("reset") ? "reset" : "delete", a1, null} : null;
      }
      case "pregen", "vorgenerieren" -> {
        return has(a, 2, "stop") ? new String[] {"pregen stop", a1, null} : null;
      }
      case "backup", "sicherung" -> {
        if (has(a, 2, "restore", "einspielen")) {
          return a.length > 4 && a[4].equalsIgnoreCase("confirm") ? new String[] {"backup restore", a1, a[3]} : null;
        }
        if (has(a, 2, "auto")) {
          return new String[] {"backup auto", a1, a.length > 3 ? a[3] : null};
        }
        return a.length <= 2 || has(a, 2, "now", "jetzt") ? new String[] {"backup", a1, null} : null;
      }
      case "packs", "pakete" -> {
        if (has(a, 1, "create", "neu", "delete", "löschen")) {
          return new String[] {"packs " + a1, null, join(a, 2)};
        }
        return has(a, 2, "on", "off") ? new String[] {"packs " + a[2].toLowerCase(Locale.ROOT), a1,
            a.length > 3 ? a[3] : null} : null;
      }
      case "backups", "sicherungen" -> {
        return has(a, 1, "schedule", "zeitplan", "node", "knoten", "ort", "now", "jetzt")
            ? new String[] {"backups " + a1, null, a.length > 2 ? a[2] : null} : null;
      }
      case "update", "updates" -> {
        return has(a, 2, "confirm") ? new String[] {"update", a1, null} : null;
      }
      case "plugins", "mods" -> {
        return has(a, 2, "add", "remove") ? new String[] {"plugins " + a[2].toLowerCase(Locale.ROOT), a1, join(a, 3)} : null;
      }
      case "access", "zugang" -> {
        return a.length > 2 ? new String[] {"access " + a[2].toLowerCase(Locale.ROOT), a1, join(a, 3)} : null;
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
        return new String[] {base + " " + a1, a.length > 2 ? a[2] : null, join(a, 3)};
      }
      case "chat" -> {
        return has(a, 1, "on", "off") ? new String[] {"chat " + a1, a.length > 2 ? a[2] : null, null} : null;
      }
      case "setup", "einrichtung" -> {
        return has(a, 1, "reset", "hide", "show") ? new String[] {"setup " + a1, null, null} : null;
      }
      case "web", "dashboard" -> {
        if (a1 == null) {
          return new String[] {"web code", null, null};
        }
        return a1.equals("remove") ? new String[] {"web remove", a.length > 2 ? a[2] : null, null} : null;
      }
      case "set" -> {
        return new String[] {"set " + a1, null, join(a, 2)};
      }
      case "motd" -> {
        return new String[] {"motd", null, join(a, 1)};
      }
      case "maintenance", "wartung" -> {
        if (a1 == null || a1.equals("status") || a1.equals("list")) {
          return null;
        }
        boolean net = a1.equals("on") || a1.equals("off") || a1.equals("an") || a1.equals("aus");
        String op = net ? a1 : a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "?";
        op = op.equals("an") ? "on" : op.equals("aus") ? "off" : op;
        return new String[] {"maintenance " + op, net ? "Netzwerk" : a1, join(a, net ? 2 : 3)};
      }
      case "ban", "mute", "kick", "warn", "unban", "unmute" -> {
        return new String[] {sub, a.length > 1 ? a[1] : null, join(a, 2)};
      }
      case "reports" -> {
        return has(a, 1, "close", "done", "erledigt") ? new String[] {"report close", a.length > 2 ? "#" + a[2] : null, join(a, 3)} : null;
      }
      case "report", "melden" -> {
        return new String[] {"report", a.length > 1 ? a[1] : null, join(a, 2)};
      }
      case "livemap", "karte" -> {
        return has(a, 2, "on", "off", "render") ? new String[] {"livemap " + a[2].toLowerCase(Locale.ROOT), a1, null} : null;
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
    src.sendRichMessage(Msg.error("Das dürfen nur Admins oder der Besitzer des Servers."));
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

  private boolean requireAdmin(CommandSource src) {
    if (isAdmin(src)) {
      return true;
    }
    markDenied();
    src.sendRichMessage(Msg.error("Das dürfen nur Admins (MCNET_ADMINS)."));
    return false;
  }

  private static String arg(String[] a, int i, String usage) {
    if (a.length <= i || a[i].isBlank()) {
      throw new UserException("Benutzung: " + usage);
    }
    return a[i].toLowerCase(Locale.ROOT);
  }

  private static String who(CommandSource src) {
    return src instanceof Player p ? p.getUsername() : src instanceof WebCommandSource w ? w.name() : "Konsole";
  }

  // ---------------------------------------------------------------- commands

  private void help(CommandSource src) {
    List<String> l = new ArrayList<>();
    l.add("<gold><b>mcnet</b></gold> <gray>– Server on the go</gray>");
    l.add(cmd("/mc list", "alle Server anzeigen"));
    l.add(cmd("/mc join <name>", "beitreten (startet den Server bei Bedarf)"));
    l.add(cmd("/mc info <name>", "Details"));
    l.add(cmd("/mc modpack <name>", "Link zum Client-Pack eines Mod-Servers"));
    l.add(cmd("/lobby", "zurück in die Lobby"));
    l.add(cmd("/msg <spieler> <text>", "private Nachricht im ganzen Netzwerk, Antwort mit /r"));
    l.add(cmd("/find <spieler>", "auf welchem Server ist jemand?"));
    l.add(cmd("/chat local|global", "Netzwerk-Chat für dich aus-/einblenden"));
    l.add(cmd("/mc link", "Discord-Account verknüpfen (für !-Befehle)"));
    l.add(cmd("/party invite <spieler>", "Gruppe, die dir auf jeden Server folgt (/pc = Party-Chat)"));
    l.add(cmd("/invite <spieler>", "auf deinen aktuellen Server einladen"));
    l.add(cmd("/stats [spieler]", "Spielzeit, Kills, Blöcke, Strecke, Fortschritte"));
    l.add(cmd("/stats top <wert> [server] [woche]", "Rangliste, z. B. /stats top kills woche"));
    l.add(cmd("/report <spieler> <grund>", "jemanden beim Team melden"));
    l.add(cmd("/map [hide|show]", "Link zur Live-Karte"));
    if (src instanceof Player cp && state.isCreator(cp.getUsername())) {
      l.add(cmd("/mc create <name> paper", "eigenen Server erstellen (max. " + state.playerServers() + " × "
          + Settings.formatRam(state.playerRamMb()) + ")"));
      l.add(cmd("/mc access <server> [open|private|add|remove]", "wer auf deinen Server darf"));
    }
    if (isStaff(src)) {
      l.add("<gold>Moderation</gold>");
      l.add(cmd("/ban <spieler> [3d|dauerhaft] [grund]", "aus dem Netzwerk bannen (/unban)"));
      l.add(cmd("/mute <spieler> [2h] [grund]", "stummschalten (/unmute)"));
      l.add(cmd("/kick <spieler> [grund]", "rauswerfen"));
      l.add(cmd("/warn <spieler> <grund>", "verwarnen"));
      l.add(cmd("/history <spieler>", "bisherige Strafen"));
      l.add(cmd("/reports", "offene Reports"));
    }
    if (isAdmin(src)) {
      l.add("<gold>Admin</gold>");
      l.add(cmd("/mc setup", "Einrichtungs-Assistent"));
      l.add(cmd("/mc maintenance [server] on|off [18:00|2h] [grund]", "Wartungsmodus"));
      l.add(cmd("/mc team [add|remove] <spieler>", "Moderatoren"));
      l.add(cmd("/mc log [suche]", "Protokoll: wer hat was gemacht"));
      l.add(cmd("/mc livemap [server on|off|render]", "Live-Karte pro Server"));
      l.add(cmd("/mc create <name> <typ> [version] [optionen]", "neuen Server erstellen"));
      l.add("<dark_gray>   z. B. </dark_gray><white>/mc create skyblock paper 1.21.4 ram=3G</white>");
      l.add(cmd("/mc types", "Typen & Optionen"));
      l.add(cmd("/mc start|stop <name>", "starten / stoppen"));
      l.add(cmd("/mc logs <name> [zeilen]", "letzte Logzeilen"));
      l.add(cmd("/mc delete <name> confirm", "Server samt Welt löschen"));
      l.add(cmd("/mc wizard", "Server per Klick zusammenstellen"));
      l.add(cmd("/mc whitelist [on|off|add|remove|list]", "Whitelist fürs Netzwerk"));
      l.add(cmd("/mc admins [add|remove|list]", "Admins verwalten"));
      l.add(cmd("/mc settings", "Limits anzeigen, ändern mit /mc set <key> <wert>"));
      l.add(cmd("/mc op <server> <spieler>", "OP auf einem Server vergeben"));
      l.add(cmd("/mc motd <text|reset>", "Server-Liste-Text (MiniMessage)"));
      l.add(cmd("/mc chat on|off <server>", "Server in den Netzwerk-Chat ein-/ausklinken"));
      l.add(cmd("/mc discord [reload|test]", "Discord-Anbindung"));
      l.add(cmd("/mc template [list|save|create|delete]", "Vorlagen"));
      l.add(cmd("/mc clone <quelle> <neu>", "Server samt Welt kopieren"));
      l.add(cmd("/mc reset <server> confirm", "Welt zurücksetzen (Map/Vorlage/neu)"));
      l.add(cmd("/mc map <server> <link>", "neue Map für einen Server"));
      l.add(cmd("/mc plugins <server> [search|add|remove]", "Plugins/Mods von Modrinth"));
      l.add(cmd("/mc web", "Code fürs Web-Dashboard"));
      l.add(cmd("/mc nodes [reload|wake <knoten>]", "Knoten (Hetzner, Homelab)"));
      l.add(cmd("/mc move <server> <knoten>", "Server samt Welt umziehen"));
      l.add(cmd("/mc update [server]", "Updates prüfen bzw. einspielen"));
      l.add(cmd("/mc creators [add|remove|limit]", "wer eigene Server erstellen darf"));
      l.add(cmd("/mc access <server> …", "Zugang zu Spieler-Servern"));
      l.add(cmd("/mc restart <server> [sek]", "Neustart mit Countdown"));
      l.add(cmd("/mc always <server> on|off", "Server immer an lassen"));
      l.add(cmd("/mc pregen <server> [stop]", "Stand der Chunk-Vorgenerierung / abbrechen"));
      l.add(cmd("/mc backup <server> [list|restore <nr>|auto on|off]", "Backup jetzt / auflisten / einspielen"));
      l.add(cmd("/mc backups [schedule <zeit>|node <knoten>|now]", "Backup-Zeitplan und -Ort"));
      l.add(cmd("/mc stats public on|off", "öffentliche Statistik-Seite (Karten-Port, /stats/)"));
      l.add(cmd("/mc packs [<server> [on|off <paket>]]", "Plugin-/Mod-Pakete an- und ausschalten"));
    }
    send(src, l);
  }

  private static String cmd(String c, String d) {
    String suggest = c.replaceAll(" [<\\[].*$", " ").replace("|stop", "").replace("|reset", "");
    return " <click:suggest_command:'" + suggest + "'><aqua>" + Msg.esc(c) + "</aqua></click>"
        + " <dark_gray>–</dark_gray> <gray>" + d + "</gray>";
  }

  private void types(CommandSource src) {
    List<String> l = new ArrayList<>();
    l.add("<gold>Typen</gold>");
    for (ServerType t : ServerType.values()) {
      l.add(" <aqua>" + t.id() + "</aqua> <gray>– " + t.description + " (ab " + t.minMajor + "."
          + t.minMinor + ")</gray>");
    }
    l.add(" <aqua>vanilla</aqua> <gray>– Fabric ohne Gameplay-Mods (Vanilla geht hinter einem "
        + "Proxy nicht sicher)</gray>");
    l.add("<gold>Version</gold> <gray>latest, 26.1, 1.21.4, 1.20.1 … (Standard: latest)</gray>");
    l.add("<gold>Optionen</gold> <gray>(key=value, beliebig viele)</gray>");
    l.add(" <aqua>ram=3G</aqua> <gray>Heap (Standard " + mgr.settings().defaultRam() + ", max "
        + mgr.settings().maxRamMb() + "M)</gray>");
    l.add(" <aqua>seed=123</aqua> <aqua>mode=creative</aqua> <aqua>difficulty=hard</aqua> "
        + "<aqua>level=flat</aqua> <aqua>hardcore=true</aqua> <aqua>pvp=false</aqua> "
        + "<aqua>view=8</aqua> <aqua>maxplayers=10</aqua>");
    l.add(" <aqua>modrinth=lithium,chunky</aqua> <gray>Mods/Plugins von Modrinth</gray>");
    l.add("<gold>Modpacks</gold> <gray>/mc create \\<name> modpack \\<mc-version> pack=… loader=…</gray>");
    l.add(" <aqua>pack=curseforge:craftoria</aqua> <gray>oder</gray> <aqua>pack=modrinth:cobblemon-fabric</aqua> <gray>oder Link zur Seite</gray>");
    l.add(" <aqua>loader=neoforge|forge|fabric</aqua> <gray>– Loader und Version stehen auf der Modpack-Seite</gray>");
    l.add(" <aqua>java=17</aqua> <gray>Java-Version erzwingen (sonst automatisch)</gray>");
    l.add(" <aqua>map=https://…zip</aqua> <gray>Welt aus einer Map-Zip</gray>");
    l.add(" <aqua>packs=performance,komfort,bauen</aqua> <gray>Plugin-/Mod-Pakete gleich mit (siehe /mc packs)</gray>");
    l.add(" <aqua>pregen=2000</aqua> <gray>Welt im Radius (Blöcke) mit Chunky vorgenerieren – Server ist bis dahin gesperrt</gray>");
    l.add(" <aqua>border=true</aqua> <gray>dazu die Weltgrenze auf den Radius setzen</gray>");
    l.add(" <aqua>channel=experimental</aqua> <gray>Paper: Experimental-Builds (neue MC-Versionen vor dem Release)</gray>");
    l.add("<gold>Eigene Jar</gold> <gray>/mc create \\<name> custom [version] jar=https://…/server.jar</gray>");
    l.add(" <gray>oder im Dashboard hochladen. Paper/Purpur/Fabric laufen übers Netzwerk, Vanilla/Spigot/Forge "
        + "per Direktverbindung (eigener Port). Erkennung überschreiben: </gray><aqua>jarkind=paper|fabric|direct</aqua>");
    l.add(" <aqua>template=name</aqua> <gray>aus einer Vorlage (Typ/Version dann optional)</gray>");
    send(src, l);
  }

  private void list(CommandSource src) {
    List<ManagedServer> all = mgr.all();
    long running = all.stream().filter(s -> s.running).count();
    List<String> l = new ArrayList<>();
    l.add("<gold>Server</gold> <gray>(" + running + " von max. " + mgr.settings().maxRunning()
        + " laufen)</gray>");
    if (all.isEmpty()) {
      l.add(" <gray>Noch keine. Erstelle einen mit</gray> "
          + "<click:suggest_command:'/mc create '><aqua>/mc create <name> <typ> [version]</aqua></click>"
          .replace("<name> <typ>", "\\<name> \\<typ>"));
    }
    for (ManagedServer s : all) {
      String dot;
      if (mgr.isPending(s.name)) {
        dot = "<yellow>◐</yellow>";
      } else if (mgr.isBusy(s.name)) {
        dot = "<gold>◑</gold>";
      } else if (s.running) {
        dot = "<green>●</green>";
      } else {
        dot = "<dark_gray>○</dark_gray>";
      }
      int players = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
      l.add(" " + dot + " <white>" + s.name + "</white> <gray>" + s.type.id() + " " + s.versionLabel()
          + (s.running ? " · " + players + " Spieler" : " · schläft")
          + (HealthWatch.usageText(s).isEmpty() ? "" : " · " + HealthWatch.usageText(s)) + "</gray> "
          + "<click:run_command:'/mc join " + s.name + "'><hover:show_text:'<gray>Beitreten'>"
          + "<green>[Beitreten]</green></hover></click>");
    }
    send(src, l);
  }

  private void info(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc info <name>");
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server '" + name + "' gibt es nicht.");
    }
    String status = mgr.isPending(s.name) ? "startet" : mgr.isBusy(s.name) ? "beschäftigt"
        : s.running ? "läuft" : "schläft";
    int players = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
    String created = s.createdAt > 0
        ? new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(s.createdAt)) : "?";
    send(src, java.util.Arrays.asList(
        "<gold>" + s.name + "</gold>",
        " <gray>Status:</gray> <white>" + status + "</white>",
        " <gray>Typ:</gray> <white>" + s.type.id() + " " + s.versionLabel() + "</white>",
        " <gray>Knoten:</gray> <white>" + (s.remote() ? s.node : "Hetzner (local)") + "</white>",
        " <gray>RAM:</gray> <white>" + s.ram + "</white>"
            + (HealthWatch.usageText(s).isEmpty() ? "" : " <gray>(" + HealthWatch.usageText(s) + ")</gray>"),
        s.type == ServerType.CUSTOM ? " <gray>Server-Jar:</gray> <white>"
            + Msg.esc(s.options.getOrDefault("jarsoftware", "?")) + "</white> <gray>("
            + (s.direct() ? "nur Direktverbindung" : "über das Netzwerk") + ")</gray>" : null,
        "experimental".equals(s.options.get("channel")) ? " <gray>Kanal:</gray> <yellow>experimental</yellow>" : null,
        mgr.pregen().pregenText(s.name) != null ? " <gray>Vorgenerierung:</gray> <yellow>" + Msg.esc(mgr.pregen().pregenText(s.name))
            + "</yellow> <gray>(gesperrt bis fertig)</gray>" : null,
        " <gray>" + (s.direct() ? "Adresse (Mehrspieler-Menü)" : "Direkt verbinden") + ":</gray> <white>"
            + Msg.esc(mgr.routing().connectAddress(s)) + "</white>",
        " <gray>Spieler:</gray> <white>" + players + "</white>",
        " <gray>Erstellt von:</gray> <white>" + Msg.esc(s.owner) + "</white> <gray>am " + created
            + "</gray>"));
  }

  private void lobby(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
    if (lobby.isEmpty()) {
      throw new UserException("Lobby-Server '" + mgr.settings().lobbyServer() + "' ist nicht konfiguriert.");
    }
    p.createConnectionRequest(lobby.get()).fireAndForget();
  }

  private void join(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    String name = arg(a, 1, "/mc join <name>");
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server '" + name + "' gibt es nicht. Siehe /mc list");
    }
    boolean alreadyThere = p.getCurrentServer()
        .map(c -> c.getServerInfo().getName().equals(s.name)).orElse(false);
    if (alreadyThere) {
      throw new UserException("Du bist schon auf " + s.name + ".");
    }
    if (s.running && !mgr.isPending(s.name) && s.registered != null) {
      mgr.routing().sendModpackHint(p, s);
      p.createConnectionRequest(s.registered).fireAndForget();
      return;
    }
    mgr.routing().connectWhenReady(p, s.name, mgr.ensureRunning(s.name));
  }

  private void create(CommandSource src, String[] a) {
    String usage = "/mc create <name> <typ> [version] [key=value …]  oder  /mc create <name> template=<vorlage>";
    String name = arg(a, 1, usage);
    ServerType type = null;
    String version = null;
    int i = 2;
    if (a.length > 2 && !a[2].contains("=")) {
      type = ServerType.parse(a[2]);
      i = 3;
      if (a.length > 3 && !a[3].contains("=")) {
        version = MinecraftVersions.normalize(a[3]);
        i = 4;
      }
    }
    Map<String, String> opts = parseOptions(a, i);
    String tplName = opts.get("template");
    if (tplName != null) {
      Templates.Template t = mgr.templates() == null ? null : mgr.templates().get(tplName);
      if (t == null) {
        throw new UserException("Vorlage '" + tplName + "' gibt es nicht. /mc template list");
      }
      if (type == null) {
        type = ServerType.parse(t.type());
      }
      if (version == null) {
        version = t.version();
      }
      Map<String, String> merged = new LinkedHashMap<>(t.options());
      merged.remove("template");
      merged.putAll(opts); // eigene Angaben gewinnen
      if (!merged.containsKey("ram") && t.ram() != null) {
        merged.put("ram", t.ram());
      }
      opts = merged;
    }
    if (type == null) {
      throw new UserException("Benutzung: " + usage);
    }
    if (version == null) {
      version = "LATEST";
    }
    String ram = opts.getOrDefault("ram", type.isModded()
        ? modpackDefaultRam() : mgr.settings().defaultRam()).toUpperCase(Locale.ROOT);
    if (a.length > 2 && "vanilla".equalsIgnoreCase(a[2])) {
      src.sendRichMessage(Msg.info("vanilla → Fabric ohne Gameplay-Mods (nötig für den Proxy)."));
    }
    boolean playerServer = !isAdmin(src);
    if (playerServer && type == ServerType.CUSTOM) {
      throw new UserException("Eigene Server-Jars dürfen nur Admins verwenden.");
    }
    if (playerServer) {
      if (!opts.containsKey("ram") && MinecraftVersions.parseRamMb(ram) > state.playerRamMb()) {
        ram = Settings.formatRam(state.playerRamMb());
      }
      checkPlayerQuota(src, opts, ram);
    }
    ServerManager.CreateRequest req =
        new ServerManager.CreateRequest(name, type, version, ram, who(src), opts);
    CompletableFuture<RegisteredServer> f =
        mgr.create(req, m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
    if (playerServer) {
      state.initAccess(name); // Spieler-Server starten privat
      src.sendRichMessage(Msg.info("Dein Server ist privat. Freunde einladen: <white>/mc access " + name
          + " add \\<spieler></white> oder auf dem Server <white>/invite \\<spieler></white>"));
    }
    src.sendRichMessage(Msg.ok("Erstelle <aqua>" + name + "</aqua> (" + type.id() + " "
        + version + ", " + ram + ") …"));
    if (src instanceof Player p) {
      mgr.routing().connectWhenReady(p, name, f);
    } else {
      f.whenComplete((rs, err) -> src.sendRichMessage(err == null
          ? Msg.ok(name + " läuft.") : Msg.error(Msg.describe(err))));
    }
  }

  private void checkPlayerQuota(CommandSource src, Map<String, String> opts, String ram) {
    if (!(src instanceof Player p) || !state.isCreator(p.getUsername())) {
      throw new UserException("Eigene Server darfst du erst erstellen, wenn ein Admin dich freischaltet.");
    }
    for (String k : List.of("node", "java", "loaderversion", "pregen", "border")) {
      if (opts.containsKey(k)) {
        throw new UserException("Die Option " + k + "= dürfen nur Admins setzen.");
      }
    }
    if (MinecraftVersions.parseRamMb(ram) > state.playerRamMb()) {
      throw new UserException("Eigene Server haben höchstens " + Settings.formatRam(state.playerRamMb()) + " RAM.");
    }
    long owned = mgr.all().stream()
        .filter(x -> x.owner != null && x.owner.equalsIgnoreCase(p.getUsername()) && state.hasAccessEntry(x.name))
        .count();
    if (owned >= state.playerServers()) {
      throw new UserException("Du hast schon " + owned + " eigene(n) Server (max. " + state.playerServers()
          + "). Lösche erst einen mit /mc delete <name> confirm.");
    }
  }

  // ---------------------------------------------------------------- Spieler-Server

  /** /mc access <server> [open|private|add <spieler>|remove <spieler>] */
  private void access(CommandSource src, String[] a) {
    String usage = "/mc access <server> [open|private|add <spieler>|remove <spieler>]";
    String server = arg(a, 1, usage);
    ManagedServer s = mgr.get(server);
    if (s == null) {
      throw new UserException("Server gibt es nicht.");
    }
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "show";
    switch (op) {
      case "open", "offen" -> {
        state.setOpen(server, true);
        src.sendRichMessage(Msg.ok(server + " ist jetzt <white>offen</white> – alle im Netzwerk dürfen rein."));
      }
      case "private", "privat" -> {
        state.setOpen(server, false);
        src.sendRichMessage(Msg.ok(server + " ist jetzt <white>privat</white> – nur du, Eingeladene und Admins."));
      }
      case "add", "invite" -> {
        String player = playerArg(a, 3, usage);
        state.addMember(server, player);
        src.sendRichMessage(Msg.ok(Msg.esc(player) + " darf jetzt auf " + server
            + (state.whitelistOn() ? " (und ins Netzwerk, auch ohne Whitelist)." : ".")));
        proxy.getPlayer(player).ifPresent(t -> t.sendRichMessage(Msg.info(Msg.esc(who(src))
            + " hat dich auf <aqua>" + server + "</aqua> eingeladen. <click:run_command:'/mc join " + server
            + "'><green>[Beitreten]</green></click>")));
      }
      case "remove", "kick" -> {
        String player = playerArg(a, 3, usage);
        src.sendRichMessage(state.removeMember(server, player)
            ? Msg.ok(Msg.esc(player) + " hat keinen Zugang mehr zu " + server + ".")
            : Msg.error(Msg.esc(player) + " stand nicht auf der Liste."));
      }
      default -> {
        List<String> m = state.members(server);
        src.sendRichMessage(Msg.info("<aqua>" + server + "</aqua>: " + (!state.hasAccessEntry(server)
            ? "Admin-Server, für alle offen"
            : (state.isPrivate(server) ? "<white>privat</white>" : "<white>offen</white>") + " · Eingeladen: "
                + (m.isEmpty() ? "niemand" : Msg.esc(String.join(", ", m))))));
      }
    }
  }

  /** /mc creators [add|remove <spieler>|limit <anzahl> <ram>] */
  private void creators(CommandSource src, String[] a) {
    String usage = "/mc creators [add|remove <spieler>|limit <anzahl> <ram>]";
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String p = playerArg(a, 2, usage);
        state.addCreator(p);
        src.sendRichMessage(Msg.ok(Msg.esc(p) + " darf jetzt eigene Server erstellen ("
            + state.playerServers() + " × max. " + Settings.formatRam(state.playerRamMb()) + ")."));
      }
      case "remove" -> {
        String p = playerArg(a, 2, usage);
        src.sendRichMessage(state.removeCreator(p) ? Msg.ok(Msg.esc(p) + " darf keine Server mehr erstellen "
            + "(bestehende bleiben).") : Msg.error(Msg.esc(p) + " war nicht freigeschaltet."));
      }
      case "limit" -> {
        int n;
        try {
          n = Integer.parseInt(arg(a, 2, usage));
        } catch (NumberFormatException e) {
          throw new UserException("Anzahl als Zahl, z. B. /mc creators limit 1 3G");
        }
        int ram = MinecraftVersions.parseRamMb(arg(a, 3, usage).toUpperCase(Locale.ROOT));
        if (n < 0 || n > 10 || ram < 512) {
          throw new UserException("Anzahl 0–10, RAM mindestens 512M.");
        }
        state.setPlayerLimits(n, ram);
        src.sendRichMessage(Msg.ok("Spieler-Server: " + n + " × max. " + Settings.formatRam(ram) + "."));
      }
      default -> {
        List<String> c = state.creators();
        src.sendRichMessage(Msg.info("Dürfen Server erstellen (" + state.playerServers() + " × max. "
            + Settings.formatRam(state.playerRamMb()) + "): <white>"
            + (c.isEmpty() ? "niemand" : Msg.esc(String.join(", ", c))) + "</white>"));
      }
    }
  }

  /** /mc move <server> <knoten> */
  private void move(CommandSource src, String[] a) {
    String usage = "/mc move <server> <knoten>   (Knoten: local = Hetzner, siehe /mc nodes)";
    String server = arg(a, 1, usage);
    String target = arg(a, 2, usage);
    src.sendRichMessage(Msg.info("Ziehe " + server + " nach " + target + " um – das kann bei großen Welten dauern …"));
    mgr.mover().moveServer(server, target, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(server + " liegt jetzt auf " + target + ".")
            : Msg.error(Msg.describe(err))));
  }

  /** /mc update [server] – ohne Server: neu prüfen und auflisten. */
  private void update(CommandSource src, String[] a) {
    if (a.length > 1) {
      String server = a[1].toLowerCase(Locale.ROOT);
      UpdateChecker.Update u = mgr.updater().updateFor(server);
      if (u == null) {
        throw new UserException("Für " + server + " ist kein Update bekannt.");
      }
      if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
        src.sendRichMessage(Msg.info("<aqua>" + server + "</aqua>: " + Msg.esc(u.from()) + " → <white>"
            + Msg.esc(u.to()) + "</white>. " + (u.kind().equals("version")
                ? "<yellow>Die Welt wird dabei auf die neue Version umgestellt – das geht nicht zurück.</yellow> " : "")
            + "<click:run_command:'/mc update " + server + " confirm'><green>[Jetzt aktualisieren]</green></click>"));
        return;
      }
      mgr.updater().applyUpdate(server, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
          src.sendRichMessage(err == null ? Msg.ok(server + " ist aktualisiert.") : Msg.error(Msg.describe(err))));
      return;
    }
    src.sendRichMessage(Msg.info("Prüfe auf Updates …"));
    java.util.concurrent.CompletableFuture.runAsync(mgr.updater()::checkUpdates).whenComplete((v, err) -> {
      List<String> l = new ArrayList<>();
      l.add("<gold>Updates</gold>");
      for (ManagedServer s : mgr.all()) {
        UpdateChecker.Update u = mgr.updater().updateFor(s.name);
        if (u != null) {
          l.add(" <aqua>" + s.name + "</aqua> " + Msg.esc(u.from()) + " → <white>" + Msg.esc(u.to())
              + "</white> <click:run_command:'/mc update " + s.name + "'><green>[aktualisieren]</green></click>");
        }
      }
      if (l.size() == 1) {
        l.add(" <gray>Alles aktuell. (Server mit Version „latest“ aktualisieren sich beim Neustart selbst.)</gray>");
      }
      send(src, l);
    });
  }

  private static Map<String, String> parseOptions(String[] a, int from) {
    Map<String, String> opts = new LinkedHashMap<>();
    for (int i = from; i < a.length; i++) {
      int eq = a[i].indexOf('=');
      if (eq <= 0 || eq == a[i].length() - 1) {
        throw new UserException("Option '" + a[i] + "' muss die Form key=value haben.");
      }
      opts.put(a[i].substring(0, eq).toLowerCase(Locale.ROOT), a[i].substring(eq + 1));
    }
    return opts;
  }

  // ---------------------------------------------------------------- Vorlagen

  private void template(CommandSource src, String[] a) {
    Templates tp = mgr.templates();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "save" -> {
        String usage = "/mc template save <vorlage> <server> [mitwelt]";
        String tname = arg(a, 2, usage);
        Templates.checkName(tname);
        ManagedServer s = mgr.get(arg(a, 3, usage));
        if (s == null) {
          throw new UserException("Server gibt es nicht.");
        }
        boolean withWorld = a.length > 4 && a[4].equalsIgnoreCase("mitwelt");
        if (withWorld && (s.running || mgr.isPending(s.name))) {
          throw new UserException("Mit Welt nur, wenn der Server gestoppt ist: /mc stop " + s.name);
        }
        Map<String, String> opts = new LinkedHashMap<>(s.options);
        opts.remove("template");
        if (withWorld) {
          opts.remove("map");
          opts.remove("seed");
        }
        Templates.Template t = new Templates.Template(tname, s.type.id(), s.version, s.ram, opts,
            true, withWorld, s.name, System.currentTimeMillis());
        src.sendRichMessage(Msg.info("Speichere Vorlage " + tname + " aus " + s.name
            + (withWorld ? " (mit Welt)" : "") + " …"));
        try {
          tp.save(t);
        } catch (java.io.IOException e) {
          throw new UserException("Speichern fehlgeschlagen: " + e.getMessage());
        }
        mgr.worlds().snapshotTemplate(s.name, tname, withWorld).whenComplete((v, err) -> src.sendRichMessage(err == null
            ? Msg.ok("Vorlage <aqua>" + tname + "</aqua> gespeichert. Neu erstellen: "
                + "<click:suggest_command:'/mc create  template=" + tname + "'><aqua>/mc create \\<name> template="
                + tname + "</aqua></click>")
            : Msg.error(Msg.describe(err))));
      }
      case "create" -> {
        String usage = "/mc template create <vorlage> <typ> [version] [key=value …]";
        String tname = arg(a, 2, usage);
        Templates.checkName(tname);
        ServerType type = ServerType.parse(arg(a, 3, usage));
        int i = 4;
        String version = "LATEST";
        if (a.length > 4 && !a[4].contains("=")) {
          version = MinecraftVersions.normalize(a[4]);
          i = 5;
        }
        Map<String, String> opts = parseOptions(a, i);
        // gleiche Prüfungen wie beim Erstellen (mit Platzhalter-Namen)
        mgr.validate(new ServerManager.CreateRequest("vorlagen-test", type, version,
            opts.getOrDefault("ram", mgr.settings().defaultRam()).toUpperCase(Locale.ROOT), who(src), opts));
        try {
          tp.save(new Templates.Template(tname, type.id(), version,
              opts.containsKey("ram") ? opts.get("ram").toUpperCase(Locale.ROOT) : null, opts, false,
              false, null, System.currentTimeMillis()));
        } catch (java.io.IOException e) {
          throw new UserException("Speichern fehlgeschlagen: " + e.getMessage());
        }
        src.sendRichMessage(Msg.ok("Vorlage <aqua>" + tname + "</aqua> gespeichert."));
      }
      case "delete", "remove" -> {
        String tname = arg(a, 2, "/mc template delete <vorlage>");
        if (tp.get(tname) == null) {
          throw new UserException("Vorlage gibt es nicht.");
        }
        try {
          tp.delete(tname);
        } catch (java.io.IOException e) {
          throw new UserException("Löschen fehlgeschlagen: " + e.getMessage());
        }
        src.sendRichMessage(Msg.ok("Vorlage " + tname + " gelöscht."));
      }
      default -> {
        List<Templates.Template> list = tp.list();
        List<String> l = new ArrayList<>();
        l.add("<gold>Vorlagen</gold> <gray>(" + list.size() + ")</gray>");
        if (list.isEmpty()) {
          l.add(" <gray>Noch keine. Aus einem Server: /mc template save \\<vorlage> \\<server> [mitwelt]</gray>");
        }
        for (Templates.Template t : list) {
          String extra = t.hasFiles() ? (t.withWorld() ? " · Dateien+Welt" : " · Dateien") : "";
          String map = t.options().containsKey("map") ? " · Map" : "";
          l.add(" <white>" + t.name() + "</white> <gray>" + t.type() + " " + t.version()
              + (t.ram() != null ? " · " + t.ram() : "") + extra + map + "</gray> "
              + "<click:suggest_command:'/mc create  template=" + t.name() + "'><green>[Erstellen]</green></click>");
        }
        send(src, l);
      }
    }
  }

  // ---------------------------------------------------------------- Klonen, Zurücksetzen, Map, Plugins, Neustart

  private void cloneCmd(CommandSource src, String[] a) {
    String usage = "/mc clone <quelle> <neuer-name>";
    String from = arg(a, 1, usage);
    String to = arg(a, 2, usage);
    CompletableFuture<RegisteredServer> f = mgr.cloneServer(from, to, who(src),
        m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
    src.sendRichMessage(Msg.ok("Klone " + from + " → " + to + " …"));
    if (src instanceof Player p) {
      mgr.routing().connectWhenReady(p, to, f);
    } else {
      f.whenComplete((rs, err) -> src.sendRichMessage(err == null
          ? Msg.ok(to + " läuft.") : Msg.error(Msg.describe(err))));
    }
  }

  private void reset(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc reset <server> confirm");
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server gibt es nicht.");
    }
    if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
      String how = s.options.containsKey("map") ? "Die Map wird neu eingesetzt."
          : "Es wird eine neue Welt erzeugt.";
      src.sendRichMessage(Msg.error("Das löscht die Welt von " + name + ". " + how + " "
          + "<click:run_command:'/mc reset " + name + " confirm'><dark_red><b>[Ja, zurücksetzen]</b></dark_red></click>"));
      return;
    }
    mgr.worlds().reset(name, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(name + " ist zurückgesetzt. Starten: "
            + "<click:run_command:'/mc join " + name + "'><green>[Beitreten]</green></click>")
            : Msg.error(Msg.describe(err))));
  }

  private void mapCmd(CommandSource src, String[] a) {
    String usage = "/mc map <server> <https-link-zur-zip>";
    String name = arg(a, 1, usage);
    if (a.length < 3) {
      throw new UserException("Benutzung: " + usage);
    }
    mgr.worlds().replaceMap(name, a[2], m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok("Neue Map für " + name + " eingesetzt (alte Welt liegt als "
            + "world.old-…). /mc reset setzt künftig auf diese Map zurück.") : Msg.error(Msg.describe(err))));
  }

  private void plugins(CommandSource src, String[] a) {
    String usage = "/mc plugins <server> [list|search <suche>|add <projekt>|remove <datei>]";
    String name = arg(a, 1, usage);
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server gibt es nicht.");
    }
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "list";
    String what = PluginBrowser.usesPlugins(s) ? "Plugins" : "Mods";
    String restartHint = s.running ? " <click:run_command:'/mc restart " + name + " 30'><yellow>[Jetzt neu starten]</yellow></click>" : "";
    switch (op) {
      case "search" -> {
        if (a.length < 4) {
          throw new UserException("Benutzung: /mc plugins " + name + " search <suche>");
        }
        String q = String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length));
        mgr.plugins().pluginSearch(name, q).whenComplete((hits, err) -> {
          if (err != null) {
            src.sendRichMessage(Msg.error(Msg.describe(err)));
            return;
          }
          List<String> l = new ArrayList<>();
          l.add("<gold>" + what + " für " + name + ": \"" + Msg.esc(q) + "\"</gold>");
          if (hits.isEmpty()) {
            l.add(" <gray>Nichts gefunden (für diese Version/diesen Loader).</gray>");
          }
          for (PluginBrowser.Hit h : hits) {
            l.add(" <click:run_command:'/mc plugins " + name + " add " + h.slug() + "'><green>[+]</green></click> "
                + "<white>" + Msg.esc(h.title()) + "</white> <dark_gray>(" + h.downloads() / 1000 + "k)</dark_gray> "
                + "<gray>" + Msg.esc(h.description()) + "</gray>");
          }
          send(src, l);
        });
      }
      case "add", "install" -> {
        String slug = arg(a, 3, "/mc plugins " + name + " add <projekt>");
        src.sendRichMessage(Msg.info("Installiere " + Msg.esc(slug) + " …"));
        mgr.plugins().pluginInstall(name, slug).whenComplete((file, err) -> src.sendRichMessage(err == null
            ? Msg.ok(Msg.esc(file) + " installiert – aktiv nach dem nächsten Start." + restartHint)
            : Msg.error(Msg.describe(err))));
      }
      case "remove", "rm" -> {
        if (a.length < 4) {
          throw new UserException("Benutzung: /mc plugins " + name + " remove <datei.jar>");
        }
        String file = String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length));
        boolean ok = mgr.plugins().removePlugin(name, file);
        src.sendRichMessage(ok ? Msg.ok(Msg.esc(file) + " entfernt – wirkt nach dem nächsten Start." + restartHint)
            : Msg.error("Datei nicht gefunden."));
      }
      default -> {
        List<String> files = mgr.plugins().installedPlugins(name);
        List<String> l = new ArrayList<>();
        l.add("<gold>" + what + " auf " + name + "</gold> <gray>(" + files.size() + ")</gray> "
            + "<click:suggest_command:'/mc plugins " + name + " search '><aqua>[Suchen]</aqua></click>");
        for (String f : files) {
          l.add(" <white>" + Msg.esc(f) + "</white> <click:run_command:'/mc plugins " + name + " remove "
              + f.replace("'", "") + "'><red>[entfernen]</red></click>");
        }
        send(src, l);
      }
    }
  }

  private void restartCmd(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc restart <server> [sekunden]");
    int delay = 10;
    if (a.length > 2) {
      try {
        delay = Integer.parseInt(a[2]);
      } catch (NumberFormatException e) {
        throw new UserException("Sekunden müssen eine Zahl sein.");
      }
    }
    src.sendRichMessage(Msg.info("Neustart von " + name + " in " + delay + " s angekündigt."));
    mgr.schedules().restart(name, delay, "von " + who(src)).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " ist neu gestartet.") : Msg.error(Msg.describe(err))));
  }

  /** /mc pregen &lt;server&gt; [stop] – Stand der Vorgenerierung bzw. abbrechen. */
  private void pregen(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc pregen <server> [stop]");
    if (mgr.get(name) == null) {
      throw new UserException("Server gibt es nicht.");
    }
    if (a.length > 2 && a[2].equalsIgnoreCase("stop")) {
      mgr.pregen().cancelPregen(name).whenComplete((v, err) -> src.sendRichMessage(err == null
          ? Msg.ok("Vorgenerierung von " + name + " abgebrochen – der Server ist offen.")
          : Msg.error(Msg.describe(err))));
      return;
    }
    String t = mgr.pregen().pregenText(name);
    src.sendRichMessage(t == null
        ? Msg.info("Auf " + name + " läuft keine Vorgenerierung. Beim Erstellen: <white>pregen=2000</white> "
            + "<gray>(Radius in Blöcken)</gray>, optional <white>border=true</white>.")
        : Msg.info("<aqua>" + name + "</aqua> wird vorgeneriert: <white>" + Msg.esc(t) + "</white> "
            + "<click:run_command:'/mc pregen " + name + " stop'><red>[abbrechen]</red></click>"));
  }

  private BackupService backupsOrFail() {
    BackupService b = mgr.backups();
    if (b == null) {
      throw new UserException("Backups sind noch nicht bereit.");
    }
    return b;
  }

  private static final java.time.format.DateTimeFormatter BACKUP_TIME =
      java.time.format.DateTimeFormatter.ofPattern("dd.MM. HH:mm");

  String backupLabel(BackupService.Entry e) {
    String when = java.time.Instant.ofEpochMilli(e.time()).atZone(java.time.ZoneId.of(mgr.settings().timezone()))
        .format(BACKUP_TIME);
    String kind = switch (e.kind()) {
      case "auto" -> "automatisch";
      case "manual" -> "manuell";
      default -> "vor Wiederherstellung";
    };
    return when + " · " + kind + " · " + BackupService.size(e.size()) + " · " + e.node();
  }

  /** /mc backup &lt;server&gt; [list|restore &lt;nr|datei&gt; [confirm]|auto on|off]. */
  private void backup(CommandSource src, String[] a) {
    String usage = "/mc backup <server> [list|restore <nr>|auto on|off]";
    String name = arg(a, 1, usage).toLowerCase(Locale.ROOT);
    if (mgr.get(name) == null) {
      throw new UserException("Server gibt es nicht. (Einstellungen: /mc backups)");
    }
    BackupService b = backupsOrFail();
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "now";
    switch (op) {
      case "now", "jetzt" -> {
        src.sendRichMessage(Msg.info("Backup von <aqua>" + name + "</aqua> läuft …"));
        b.create(name, "manual", m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((e, err) ->
            src.sendRichMessage(err == null ? Msg.ok("Backup fertig: " + Msg.esc(backupLabel(e))
                + " <click:run_command:'/mc backup " + name + " list'><gray>[alle anzeigen]</gray></click>")
                : Msg.error(Msg.describe(err))));
      }
      case "list", "liste" -> CompletableFuture.supplyAsync(() -> {
        try {
          return b.list(name);
        } catch (java.io.IOException e) {
          throw new UserException("Backups nicht lesbar: " + e.getMessage());
        }
      }).whenComplete((list, err) -> {
        if (err != null) {
          src.sendRichMessage(Msg.error(Msg.describe(err)));
          return;
        }
        if (list.isEmpty()) {
          src.sendRichMessage(Msg.info("Noch keine Backups von " + name + ". "
              + "<click:run_command:'/mc backup " + name + "'><green>[Jetzt sichern]</green></click>"));
          return;
        }
        List<String> l = new ArrayList<>();
        l.add("<gold>Backups von " + name + "</gold> <gray>(die letzten " + BackupService.KEEP + " bleiben)</gray>");
        for (int i = 0; i < list.size(); i++) {
          BackupService.Entry e = list.get(i);
          l.add(" <white>" + (i + 1) + ".</white> " + Msg.esc(backupLabel(e)) + " <click:suggest_command:'/mc backup "
              + name + " restore " + (i + 1) + " confirm'><yellow>[einspielen]</yellow></click>");
        }
        send(src, l);
      });
      case "restore", "einspielen" -> {
        if (a.length < 4) {
          throw new UserException("Benutzung: /mc backup " + name + " restore <nr> confirm – Nummern: /mc backup "
              + name + " list");
        }
        String which = a[3];
        boolean confirm = a.length > 4 && a[4].equalsIgnoreCase("confirm");
        CompletableFuture.supplyAsync(() -> {
          try {
            List<BackupService.Entry> list = b.list(name);
            if (which.matches("\\d+")) {
              int i = Integer.parseInt(which) - 1;
              if (i < 0 || i >= list.size()) {
                throw new UserException("Backup Nr. " + which + " gibt es nicht – /mc backup " + name + " list");
              }
              return list.get(i);
            }
            return list.stream().filter(e -> e.file().equals(which)).findFirst()
                .orElseThrow(() -> new UserException("Backup " + which + " gibt es nicht."));
          } catch (java.io.IOException e) {
            throw new UserException("Backups nicht lesbar: " + e.getMessage());
          }
        }).thenCompose(e -> {
          if (!confirm) {
            src.sendRichMessage(Msg.info("<yellow>" + name + "</yellow> auf den Stand <white>" + Msg.esc(backupLabel(e))
                + "</white> zurücksetzen? Der aktuelle Stand wird vorher gesichert"
                + (mgr.get(name).running ? ", der Server wird dafür gestoppt" : "") + ". "
                + "<click:run_command:'/mc backup " + name + " restore " + e.file() + " confirm'><red>[Ja, einspielen]</red></click>"));
            return CompletableFuture.completedFuture((BackupService.Entry) null);
          }
          src.sendRichMessage(Msg.info("Spiele Backup in <aqua>" + name + "</aqua> ein …"));
          return b.restore(name, e.file(), m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
        }).whenComplete((e, err) -> {
          if (err != null) {
            src.sendRichMessage(Msg.error(Msg.describe(err)));
          } else if (e != null) {
            src.sendRichMessage(Msg.ok(name + " steht wieder auf " + Msg.esc(backupLabel(e)) + ". "
                + "<click:run_command:'/mc start " + name + "'><green>[Starten]</green></click>"));
            mgr.event("⏪ **" + name + "** wurde auf das Backup vom " + backupLabel(e).split(" · ")[0] + " zurückgesetzt");
          }
        });
      }
      case "auto" -> {
        if (a.length < 4 || !(a[3].equalsIgnoreCase("on") || a[3].equalsIgnoreCase("off"))) {
          throw new UserException("Benutzung: /mc backup " + name + " auto on|off");
        }
        boolean on = a[3].equalsIgnoreCase("on");
        state.setBackupExcluded(name, !on);
        src.sendRichMessage(Msg.ok(name + (on ? " wird beim Zeitplan mitgesichert." : " wird beim Zeitplan übersprungen.")));
      }
      default -> throw new UserException("Benutzung: " + usage);
    }
  }

  /** /mc backups [schedule &lt;off|HH:MM|6h&gt;|node &lt;knoten|default&gt;|now]. */
  private void backups(CommandSource src, String[] a) {
    BackupService b = backupsOrFail();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "schedule", "zeitplan" -> {
        if (a.length < 3) {
          throw new UserException("Benutzung: /mc backups schedule off|04:30|6h");
        }
        b.setSchedule(a[2]);
        src.sendRichMessage(Msg.ok("Backup-Zeitplan: " + BackupService.describeSchedule(state.backupSchedule())
            + (state.backupSchedule() == null ? "" : " – gesichert werden Server, die seitdem liefen.")));
      }
      case "node", "knoten", "ort" -> {
        if (a.length < 3) {
          throw new UserException("Benutzung: /mc backups node <knoten>|default");
        }
        b.setNode(a[2]);
        src.sendRichMessage(Msg.ok(state.backupNode() == null
            ? "Backups liegen jeweils auf dem Knoten des Servers."
            : "Neue Backups landen auf " + state.backupNode() + "."));
      }
      case "now", "jetzt" -> src.sendRichMessage(b.runNow()
          ? Msg.ok("Sichere alle Server nacheinander – Ergebnis kommt im Feed/Discord.")
          : Msg.error("Es läuft schon ein Backup-Durchlauf."));
      default -> {
        String last = state.backupLastRun() == 0 ? "noch nie" : java.time.Instant.ofEpochMilli(state.backupLastRun())
            .atZone(java.time.ZoneId.of(mgr.settings().timezone())).format(BACKUP_TIME);
        send(src, List.of(
            "<gold>Backups</gold>",
            " <gray>Zeitplan:</gray> <white>" + BackupService.describeSchedule(state.backupSchedule()) + "</white>"
                + (state.restartTime() != null ? " <gray>(täglicher Neustart " + state.restartTime() + ")</gray>" : ""),
            " <gray>Ort:</gray> <white>" + (state.backupNode() == null ? "Knoten des jeweiligen Servers" : state.backupNode())
                + "</white>",
            " <gray>Aufbewahrung:</gray> <white>die letzten " + BackupService.KEEP + " je Server</white>",
            " <gray>Letzter Lauf:</gray> <white>" + last + (b.lastRunSummary == null ? "" : " – " + Msg.esc(b.lastRunSummary))
                + "</white>",
            " <gray>Ausgenommen:</gray> <white>" + (state.backupExcludedAll().isEmpty() ? "–"
                : String.join(", ", state.backupExcludedAll())) + "</white>",
            " <click:suggest_command:'/mc backups schedule 04:30'><aqua>[Zeitplan]</aqua></click> "
                + "<click:suggest_command:'/mc backups node '><aqua>[Ort]</aqua></click> "
                + "<click:run_command:'/mc backups now'><green>[Alle jetzt sichern]</green></click>"));
      }
    }
  }

  /** /mc packs · /mc packs &lt;server&gt; [on|off &lt;paket&gt;] · /mc packs create &lt;name&gt; &lt;projekte&gt; · delete &lt;id&gt;. */
  private void packs(CommandSource src, String[] a) {
    PluginPacks pk = mgr.packs();
    if (pk == null) {
      throw new UserException("Pakete sind noch nicht bereit.");
    }
    if (a.length < 2) {
      List<String> l = new ArrayList<>();
      l.add("<gold>Pakete</gold> <gray>– an/aus je Server: /mc packs <server></gray>");
      for (PluginPacks.Pack p : pk.all()) {
        String items = p.builtin()
            ? "Plugins: " + listOr(p.items().get("plugin")) + " · Fabric: " + listOr(p.items().get("fabric"))
                + " · NeoForge: " + listOr(p.items().get("neoforge"))
            : String.join(", ", p.items().get("any"));
        l.add(" <aqua>" + p.id() + "</aqua> <white>" + Msg.esc(p.name()) + "</white>" + (p.builtin() ? "" : " <gray>(eigenes)</gray>"));
        l.add("   <gray>" + Msg.esc(items) + "</gray>");
      }
      send(src, l);
      return;
    }
    String first = a[1].toLowerCase(Locale.ROOT);
    if (first.equals("create") || first.equals("neu")) {
      if (a.length < 4) {
        throw new UserException("Benutzung: /mc packs create <name> <projekt,projekt,…>");
      }
      PluginPacks.Pack p = pk.saveCustom(a[2], "", List.of(join(a, 3)), null);
      src.sendRichMessage(Msg.ok("Paket <aqua>" + p.id() + "</aqua> angelegt: " + Msg.esc(String.join(", ", p.items().get("any")))));
      return;
    }
    if (first.equals("delete") || first.equals("löschen")) {
      String id = arg(a, 2, "/mc packs delete <paket>");
      pk.deleteCustom(id.toLowerCase(Locale.ROOT));
      src.sendRichMessage(Msg.ok("Paket " + id + " gelöscht (bleibt auf Servern liegen, bis es dort ausgeschaltet wird)."));
      return;
    }
    ManagedServer s = mgr.get(first);
    if (s == null) {
      throw new UserException("Server gibt es nicht. Benutzung: /mc packs <server> [on|off <paket>]");
    }
    if (a.length >= 4 && (a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("off"))) {
      boolean on = a[2].equalsIgnoreCase("on");
      String id = a[3].toLowerCase(Locale.ROOT);
      src.sendRichMessage(Msg.info((on ? "Schalte " : "Entferne ") + id + " auf " + s.name + " …"));
      mgr.plugins().setPack(s.name, id, on, m -> { }).whenComplete((r, err) -> {
        if (err != null) {
          src.sendRichMessage(Msg.error(Msg.describe(err)));
          return;
        }
        src.sendRichMessage(Msg.ok("Paket " + id + (on ? " an" : " aus") + " auf " + s.name + ": " + Msg.esc(r.text())
            + (s.running ? " <click:run_command:'/mc restart " + s.name + " 30'><yellow>[Jetzt neu starten]</yellow></click>"
                : "")));
      });
      return;
    }
    java.util.Set<String> on = state.serverPacks(s.name);
    String pf = PluginPacks.platform(s);
    List<String> l = new ArrayList<>();
    l.add("<gold>Pakete auf " + s.name + "</gold> <gray>(" + (pf == null ? "kann keine Plugins/Mods laden" : pf) + ")</gray>");
    for (PluginPacks.Pack p : pk.all()) {
      boolean enabled = on.contains(p.id());
      List<String> items = PluginPacks.itemsFor(p, s);
      l.add(" " + (enabled ? "<green>●</green>" : "<gray>○</gray>") + " <white>" + Msg.esc(p.name()) + "</white> <gray>"
          + Msg.esc(items.isEmpty() ? "– hier nichts nötig" : String.join(", ", items)) + "</gray> "
          + "<click:run_command:'/mc packs " + s.name + (enabled ? " off " : " on ") + p.id() + "'>"
          + (enabled ? "<red>[aus]</red>" : "<green>[an]</green>") + "</click>");
    }
    send(src, l);
  }

  private static String listOr(List<String> l) {
    return l == null || l.isEmpty() ? "–" : String.join(", ", l);
  }

  private void always(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc always <server> on|off");
    if (mgr.get(name) == null) {
      throw new UserException("Server gibt es nicht.");
    }
    boolean on = a.length < 3 || a[2].equalsIgnoreCase("on");
    state.setAlwaysOn(name, on);
    src.sendRichMessage(Msg.ok(name + (on ? " bleibt jetzt immer an (kein Schlafmodus, startet automatisch)."
        : " schläft wieder, wenn er leer ist.")));
  }

  private volatile PlaytimeStats stats;

  public void setStats(PlaytimeStats s) {
    this.stats = s;
  }

  /** Adresse der öffentlichen Statistik-Seite (null = keine Karte bzw. ausgeschaltet). */
  String statsUrl() {
    LiveMap m = mapRef;
    GameStats gs = mgr.gameStats();
    String u = m == null ? null : m.url();
    return u == null || gs == null || !gs.publicPage() ? null : u.replaceFirst("map/$", "") + "stats/";
  }

  /**
   * /mc stats [spieler] – Profil; /mc stats top &lt;wert&gt; [server] [woche] – Rangliste;
   * /mc stats public on|off – öffentliche Seite (Admin).
   */
  private void stats(CommandSource src, String[] a) {
    PlaytimeStats st = stats;
    if (st == null) {
      throw new UserException("Statistik ist nicht verfügbar.");
    }
    GameStats gs = mgr.gameStats();
    List<String> l = new ArrayList<>();
    String first = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (first.equals("public") || first.equals("öffentlich")) {
      if (!requireAdmin(src) || gs == null) {
        return;
      }
      if (a.length < 3) {
        throw new UserException("Benutzung: /mc stats public on|off – Statistik-Seite ist "
            + (gs.publicPage() ? "an" : "aus"));
      }
      boolean on = a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("an");
      gs.setPublicPage(on);
      gs.save();
      audit(src, "stats", "public", on ? "on" : "off");
      String u = statsUrl();
      src.sendRichMessage(Msg.ok("Öffentliche Statistik-Seite ist jetzt " + (on ? "an" : "aus") + "."
          + (on && u != null ? " <click:open_url:'" + u + "'><aqua><u>" + Msg.esc(u) + "</u></aqua></click>" : "")));
      return;
    }
    if (first.equals("top") || first.equals("rang") || first.equals("bestenliste")) {
      if (gs == null) {
        throw new UserException("Spielerstatistik ist nicht verfügbar.");
      }
      String metric = GameStats.alias(a.length > 2 ? a[2] : "spielzeit");
      String server = null;
      boolean weekly = false;
      for (int i = 3; i < a.length; i++) {
        String x = a[i].toLowerCase(Locale.ROOT);
        if (x.equals("woche") || x.equals("week")) {
          weekly = true;
        } else if (x.equals("netz") || x.equals("netzwerk") || x.equals("alle") || x.equals("*")) {
          server = null;
        } else if (mgr.get(a[i]) != null || gs.servers().contains(a[i])) {
          server = a[i];
        } else {
          throw new UserException("Unbekannter Server '" + a[i] + "'. Benutzung: /mc stats top <wert> [server] [woche]");
        }
      }
      GameStats.Metric m = GameStats.metric(metric);
      l.add("<gold>" + m.label() + "</gold> <gray>· " + (server == null ? "Netzwerk" : Msg.esc(server))
          + " · " + (weekly ? "diese Woche" : "gesamt") + "</gray>");
      List<GameStats.Row> rows = gs.top(metric, server, weekly, 10);
      int rank = 1;
      for (GameStats.Row r : rows) {
        l.add(" <yellow>" + rank++ + ".</yellow> <white>" + Msg.esc(r.name()) + "</white> <gray>" + r.text() + "</gray>");
      }
      if (rows.isEmpty()) {
        l.add(" <gray>Noch keine Daten.</gray>");
      }
      send(src, l);
      return;
    }
    String who = a.length > 1 ? a[1] : src instanceof Player p ? p.getUsername() : null;
    if (who != null && gs != null) {
      Map<String, Object> prof = gs.profile(who);
      if (prof == null) {
        l.add(Msg.info("Für " + Msg.esc(who) + " gibt es noch keine Statistik."));
      } else {
        l.add("<gold>" + Msg.esc(String.valueOf(prof.get("name"))) + "</gold> <gray>· gesamt (Platz) · diese Woche</gray>");
        for (Object o : Json.arr(prof.get("metrics"))) {
          Map<String, Object> e = Json.obj(o);
          if (!(e.get("total") instanceof Number t) || t.longValue() <= 0) {
            continue;
          }
          Object rank = e.get("rank");
          l.add("  <gray>" + e.get("label") + ":</gray> <white>" + e.get("totalText") + "</white>"
              + (rank instanceof Number rn && rn.intValue() > 0 ? " <yellow>#" + rn + "</yellow>" : "")
              + (e.get("week") instanceof Number w && w.longValue() > 0 ? " <dark_gray>·</dark_gray> <aqua>"
                  + e.get("weekText") + "</aqua>" : ""));
        }
      }
    } else if (who != null) {
      PlaytimeStats.PlayerStat ps = st.player(who);
      l.add(ps == null ? Msg.info("Für " + Msg.esc(who) + " gibt es noch keine Statistik.")
          : "<gold>" + Msg.esc(ps.name) + "</gold> <gray>· gespielt:</gray> <white>" + PlaytimeStats.duration(ps.total) + "</white>");
    }
    if (a.length <= 1) {
      l.add("<gold>Bestenliste</gold> <gray>(Spielzeit)</gray>");
      int rank = 1;
      for (Map.Entry<String, Long> e : st.top(5)) {
        l.add(" <yellow>" + rank++ + ".</yellow> <white>" + Msg.esc(e.getKey()) + "</white> <gray>"
            + PlaytimeStats.duration(e.getValue()) + "</gray>");
      }
      l.add("<gray>Mehr: /stats top <wert> [server] [woche] – Werte: " + String.join(", ", GameStats.ALIASES) + "</gray>");
    }
    String u = statsUrl();
    if (u != null) {
      l.add("<gray>Alle Ranglisten:</gray> <click:open_url:'" + u + "'><aqua><u>" + Msg.esc(u) + "</u></aqua></click>");
    }
    send(src, l);
  }

  /** /stats – Kurzform von /mc stats für alle. */
  public static final class StatsCommand implements SimpleCommand {
    private final McCommand parent;

    public StatsCommand(McCommand parent) {
      this.parent = parent;
    }

    @Override
    public void execute(Invocation inv) {
      String[] args = new String[inv.arguments().length + 1];
      args[0] = "stats";
      System.arraycopy(inv.arguments(), 0, args, 1, inv.arguments().length);
      parent.dispatch(inv.source(), args);
    }

    @Override
    public List<String> suggest(Invocation inv) {
      String[] args = new String[Math.max(1, inv.arguments().length) + 1];
      args[0] = "stats";
      if (inv.arguments().length == 0) {
        args[1] = "";
      } else {
        System.arraycopy(inv.arguments(), 0, args, 1, inv.arguments().length);
      }
      return parent.suggestStats(inv.source(), args);
    }
  }

  public List<String> suggestStats(CommandSource src, String[] a) {
    String last = a[a.length - 1];
    GameStats gs = mgr.gameStats();
    if (a.length == 2) {
      List<String> o = new ArrayList<>(List.of("top"));
      if (isAdmin(src)) {
        o.add("public");
      }
      o.addAll(onlineNames());
      return filter(o, last);
    }
    if (a[1].equalsIgnoreCase("top")) {
      if (a.length == 3) {
        return filter(GameStats.ALIASES, last);
      }
      List<String> o = new ArrayList<>(List.of("woche"));
      if (gs != null) {
        o.addAll(gs.servers());
      }
      return filter(o, last);
    }
    if (a[1].equalsIgnoreCase("public") && a.length == 3 && isAdmin(src)) {
      return filter(List.of("on", "off"), last);
    }
    return List.of();
  }

  private volatile WebAccounts webAccounts;
  private volatile String webUrl;

  public String webUrl() {
    return webUrl;
  }

  private volatile SetupAssistant setup;
  private volatile LobbyBridge lobbyBridge;

  public void setSetup(SetupAssistant s, LobbyBridge bridge) {
    this.setup = s;
    this.lobbyBridge = bridge;
  }

  /** /mc setup – Einrichtungs-Assistent: in der Lobby als Menü, sonst Stand + Wege dorthin. */
  private void setupCmd(CommandSource src, String[] a) {
    SetupAssistant s = setup;
    if (s == null) {
      throw new UserException("Assistent nicht verfügbar.");
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (op.equals("reset") || op.equals("hide") || op.equals("show")) {
      s.apply(op.equals("hide") ? "dismiss" : op, null);
      src.sendRichMessage(Msg.ok(op.equals("hide") ? "Einrichtung ausgeblendet – zurück mit /mc setup show."
          : op.equals("show") ? "Einrichtung wird wieder angezeigt." : "Einrichtung zurückgesetzt."));
      return;
    }
    if (src instanceof Player p && p.getCurrentServer().map(c -> c.getServerInfo().getName())
        .filter(n -> n.equals(mgr.settings().lobbyServer())).isPresent() && lobbyBridge != null) {
      lobbyBridge.pushEvent(p, "setup");
      return;
    }
    List<String> l = new ArrayList<>();
    l.add("<gold><b>Einrichtung</b></gold> <gray>" + s.doneCount() + " von " + SetupAssistant.STEPS.size() + " erledigt");
    for (SetupAssistant.Step st : SetupAssistant.STEPS) {
      l.add((s.done(st.id()) ? " <green>✔</green> " : " <gray>○</gray> ") + "<white>" + st.label() + "</white> <dark_gray>– "
          + Msg.esc(st.hint()));
    }
    l.add("<gray>Weiter in der Lobby (<white>/lobby</white>, dann <white>/mc setup</white>)"
        + (webUrl == null || webUrl.isBlank() ? "" : " oder im Dashboard: <aqua><click:open_url:'" + webUrl + "/#/setup'>"
            + Msg.esc(webUrl) + "/#/setup</click></aqua>"));
    send(src, l);
  }

  public void setWeb(WebAccounts accounts, String url) {
    this.webAccounts = accounts;
    this.webUrl = url;
  }

  /** /mc web – Registrierungscode fürs Dashboard; /mc web remove <name> – Konto löschen. */
  private void web(CommandSource src, String[] a) {
    WebAccounts acc = webAccounts;
    if (acc == null) {
      throw new UserException("Das Dashboard ist aus (MCNET_WEB_PORT=0 oder Startfehler, siehe Log).");
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (op.equals("list")) {
      List<String> names = acc.names();
      src.sendRichMessage(Msg.info("Dashboard-Konten: <white>" + (names.isEmpty() ? "keine"
          : Msg.esc(String.join(", ", names))) + "</white>"));
      return;
    }
    if (op.equals("remove") || op.equals("delete")) {
      String name = arg(a, 2, "/mc web remove <spieler>");
      src.sendRichMessage(acc.remove(name) ? Msg.ok("Dashboard-Konto von " + Msg.esc(name) + " gelöscht.")
          : Msg.error("Kein Konto für " + Msg.esc(name) + "."));
      return;
    }
    if (!(src instanceof Player p)) {
      throw new UserException("Den Code bekommst du nur im Spiel (er gehört zu deinem Minecraft-Konto).");
    }
    String code = acc.createCode(p.getUsername());
    String url = webUrl;
    p.sendRichMessage(Msg.ok("Dein Dashboard-Code: <white><b>" + code + "</b></white> <gray>(10 min gültig)</gray>"));
    p.sendRichMessage(Msg.info("Öffne " + (url == null || url.isBlank()
        ? "das Dashboard (über Tailscale, siehe README)"
        : "<click:open_url:'" + url + "'><aqua><u>" + Msg.esc(url) + "</u></aqua></click>")
        + ", wähle <white>Konto erstellen</white>, gib den Code und ein Passwort ein. "
        + "<gray>Passwort vergessen? Einfach erneut /mc web.</gray>"));
  }

  /** /mc nodes [reload] – Knoten (Hetzner + Homelab) mit Status. */
  private void nodes(CommandSource src, String[] a) {
    if (a.length > 1 && a[1].equalsIgnoreCase("reload")) {
      src.sendRichMessage(Msg.info(Msg.esc(mgr.reloadNodes())));
    }
    if (a.length > 2 && a[1].equalsIgnoreCase("wake")) {
      String n = a[2].toLowerCase(Locale.ROOT);
      src.sendRichMessage(Msg.info("Fahre " + n + " hoch …"));
      mgr.schedules().wakeNode(n).whenComplete((v, err) -> src.sendRichMessage(err == null
          ? Msg.ok(n + " ist bereit.") : Msg.error(Msg.describe(err))));
      return;
    }
    List<String> l = new ArrayList<>();
    l.add("<gold>Knoten</gold>");
    for (NodeRegistry.Node n : mgr.nodes().all()) {
      int count = 0;
      int used = 0;
      for (ManagedServer s : mgr.all()) {
        if (s.node.equals(n.name)) {
          count++;
          if (s.running) {
            used += MinecraftVersions.parseRamMb(s.ram);
          }
        }
      }
      String ram = n.local() ? "" : " <gray>RAM " + HostStats.gb(used) + "/" + HostStats.gb(n.maxRamMb) + "</gray>";
      l.add(" " + (n.online ? "<green>●</green>" : "<red>●</red>") + " <white>" + n.name + "</white> <gray>"
          + (n.local() ? "(dieser Server)" : Msg.esc(n.address)) + " · " + count + " Server</gray>" + ram
          + (n.online || n.lastError == null ? "" : " <red>" + Msg.esc(n.lastError) + "</red>"));
    }
    if (mgr.nodes().remote().isEmpty()) {
      l.add(" <gray>Noch kein Homelab-Knoten – siehe README (node-install.sh).</gray>");
    } else {
      l.add(" <gray>Server dort anlegen: </gray><white>/mc create <name> <typ> … node=" + mgr.nodes().remote().get(0).name + "</white>");
    }
    send(src, l);
  }

  private void link(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    DiscordBot d = discordRef;
    if (d == null || !d.isEnabled()) {
      throw new UserException("Discord ist nicht eingerichtet.");
    }
    String code = d.createLinkCode(p.getUsername());
    p.sendRichMessage(Msg.ok("Schreib in den Discord-Kanal: <white><b>!link " + code + "</b></white> "
        + "<gray>(10 min gültig)</gray>"));
  }

  /** Modpacks brauchen mehr RAM: 6G, aber höchstens maxram und mindestens defaultram. */
  private String modpackDefaultRam() {
    Settings c = mgr.settings();
    int mb = Math.max(MinecraftVersions.parseRamMb(c.defaultRam()), Math.min(6144, c.maxRamMb()));
    return Settings.formatRam(mb);
  }

  private void start(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc start <name>");
    src.sendRichMessage(Msg.info("Starte " + Msg.esc(name) + " …"));
    mgr.ensureRunning(name).whenComplete((rs, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " läuft. <click:run_command:'/mc join " + name
            + "'><green>[Beitreten]</green></click>")
        : Msg.error(Msg.describe(err))));
  }

  private void stop(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc stop <name>");
    src.sendRichMessage(Msg.info("Stoppe " + Msg.esc(name) + " …"));
    mgr.stop(name, "von " + who(src)).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " gestoppt. Die Welt bleibt erhalten.") : Msg.error(Msg.describe(err))));
  }

  private void delete(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc delete <name> confirm");
    if (mgr.get(name) == null) {
      throw new UserException("Server '" + name + "' gibt es nicht.");
    }
    if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
      src.sendRichMessage(Msg.error("Das löscht " + name + " samt Welt endgültig. "
          + "<click:run_command:'/mc delete " + name + " confirm'><dark_red><b>[Ja, löschen]</b>"
          + "</dark_red></click>"));
      return;
    }
    src.sendRichMessage(Msg.info("Lösche " + name + " …"));
    mgr.delete(name).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " gelöscht.") : Msg.error(Msg.describe(err))));
  }

  private void logs(CommandSource src, String[] a) {
    String name = arg(a, 1, "/mc logs <name> [zeilen]");
    int lines = 15;
    if (a.length > 2) {
      try {
        lines = Math.max(1, Math.min(60, Integer.parseInt(a[2])));
      } catch (NumberFormatException e) {
        throw new UserException("Zeilenzahl muss eine Zahl sein.");
      }
    }
    mgr.logs(name, lines).whenComplete((text, err) -> {
      if (err != null) {
        src.sendRichMessage(Msg.error(Msg.describe(err)));
        return;
      }
      List<String> l = new ArrayList<>();
      l.add("<gold>Logs von " + name + "</gold>");
      for (String line : text.split("\\R")) {
        if (!line.isBlank()) {
          String t = line.length() > 220 ? line.substring(0, 220) + "…" : line;
          l.add("<gray>" + Msg.esc(t) + "</gray>");
        }
      }
      send(src, l);
    });
  }

  private static void send(CommandSource src, List<String> lines) {
    for (String line : lines) {
      if (line == null) {
        continue;
      }
      src.sendRichMessage(line);
    }
  }

  // ---------------------------------------------------------------- whitelist / admins / settings

  private static String playerArg(String[] a, int i, String usage) {
    if (a.length <= i || !PLAYER_NAME.matcher(a[i]).matches()) {
      throw new UserException("Benutzung: " + usage + " (gültiger Minecraft-Name)");
    }
    return a[i];
  }

  private void whitelist(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "on" -> {
        state.setWhitelistOn(true);
        src.sendRichMessage(Msg.ok("Whitelist ist an. Admins kommen immer rein."));
      }
      case "off" -> {
        state.setWhitelistOn(false);
        src.sendRichMessage(Msg.ok("Whitelist ist aus – jeder kann joinen."));
      }
      case "add" -> {
        String n = playerArg(a, 2, "/mc whitelist add <spieler>");
        src.sendRichMessage(state.whitelistAdd(n)
            ? Msg.ok(n + " steht jetzt auf der Whitelist.") : Msg.info(n + " steht schon drauf."));
      }
      case "remove" -> {
        String n = playerArg(a, 2, "/mc whitelist remove <spieler>");
        src.sendRichMessage(state.whitelistRemove(n)
            ? Msg.ok(n + " wurde entfernt.") : Msg.error(n + " steht nicht drauf."));
      }
      default -> {
        List<String> names = state.whitelistNames();
        src.sendRichMessage(Msg.info("Whitelist ist " + (state.whitelistOn()
            ? "<green>an</green>" : "<red>aus</red>") + " · " + names.size() + " Spieler"));
        if (!names.isEmpty()) {
          src.sendRichMessage(" <white>" + String.join("<gray>,</gray> ", names) + "</white>");
        }
      }
    }
  }

  private void admins(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String n = playerArg(a, 2, "/mc admins add <spieler>");
        src.sendRichMessage(state.addAdmin(n)
            ? Msg.ok(n + " ist jetzt Admin.") : Msg.info(n + " ist schon Admin."));
      }
      case "remove" -> {
        String n = playerArg(a, 2, "/mc admins remove <spieler>");
        if (mgr.settings().admins().contains(n.toLowerCase(Locale.ROOT))) {
          throw new UserException(n + " steht in MCNET_ADMINS (.env) und kann nur dort entfernt werden.");
        }
        src.sendRichMessage(state.removeAdmin(n)
            ? Msg.ok(n + " ist kein Admin mehr.") : Msg.error(n + " ist kein Admin."));
      }
      default -> {
        src.sendRichMessage(Msg.info("Admins aus .env: <white>"
            + String.join(", ", mgr.settings().admins()) + "</white>"));
        src.sendRichMessage(Msg.info("Im Spiel ernannt: <white>"
            + (state.extraAdmins().isEmpty() ? "–" : String.join(", ", state.extraAdmins()))
            + "</white>"));
      }
    }
  }

  private void showSettings(CommandSource src) {
    Settings c = mgr.settings();
    send(src, List.of(
        "<gold>Einstellungen</gold> <gray>(ändern: /mc set <key> <wert>)</gray>".replace("<key> <wert>", "\\<key> \\<wert>"),
        " <aqua>maxrunning</aqua> <white>" + c.maxRunning() + "</white> <gray>gleichzeitig laufende Server</gray>",
        " <aqua>defaultram</aqua> <white>" + c.defaultRam() + "</white> <gray>Standard-RAM</gray>",
        " <aqua>maxram</aqua> <white>" + Settings.formatRam(c.maxRamMb()) + "</white> <gray>Maximal-RAM pro Server</gray>",
        " <aqua>idle</aqua> <white>" + c.idleMinutes() + " min</white> <gray>leere Server schlafen legen (0 = nie)</gray>",
        " <aqua>reserve</aqua> <white>" + Settings.formatRam(c.ramReserveMb())
            + "</white> <gray>RAM, der beim Starten immer frei bleiben muss</gray>",
        " <aqua>restart</aqua> <white>" + (state.restartTime() == null ? "aus" : state.restartTime())
            + "</white> <gray>täglicher Neustart laufender Server (mit Countdown)</gray>",
        " <gray>Immer an:</gray> <white>" + (state.alwaysOn().isEmpty() ? "–" : String.join(", ", state.alwaysOn())) + "</white>",
        " <gray>Host:</gray> <white>" + hostText() + "</white>",
        " <aqua>address</aqua> <white>" + (state.address() == null ? "–" : state.address())
            + "</white> <gray>für Direktverbindungen (z. B. 203.0.113.10.nip.io:25566)</gray>"));
  }

  /** Ändert eine Live-Einstellung, speichert sie und wendet sie sofort an. */
  void set(CommandSource src, String[] a) {
    String usage = "/mc set <maxrunning|defaultram|maxram|idle|reserve|restart|address> <wert>";
    String key = arg(a, 1, usage);
    String val = arg(a, 2, usage);
    Settings c = mgr.settings();
    try {
      switch (key) {
        case "maxrunning" -> {
          int v = Integer.parseInt(val);
          if (v < 0 || v > 20) {
            throw new UserException("maxrunning muss zwischen 0 und 20 liegen.");
          }
          state.setSettings(v, null, null, null);
        }
        case "defaultram" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 512 || mb > c.maxRamMb()) {
            throw new UserException("defaultram muss zwischen 512M und maxram ("
                + Settings.formatRam(c.maxRamMb()) + ") liegen.");
          }
          state.setSettings(null, Settings.formatRam(mb), null, null);
        }
        case "maxram" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 512 || mb > 65536 || mb < MinecraftVersions.parseRamMb(c.defaultRam())) {
            throw new UserException("maxram muss mindestens defaultram (" + c.defaultRam() + ") sein.");
          }
          state.setSettings(null, null, mb, null);
        }
        case "address" -> {
          if (val.equalsIgnoreCase("reset")) {
            state.setAddress(null);
          } else if (!val.matches("[A-Za-z0-9.\\-]{3,100}(:[0-9]{1,5})?")) {
            throw new UserException("Adresse z. B. 203.0.113.10.nip.io:25566");
          } else {
            state.setAddress(val.toLowerCase(Locale.ROOT));
          }
        }
        case "restart" -> {
          if (val.equalsIgnoreCase("off") || val.equalsIgnoreCase("aus")) {
            state.setRestartTime(null);
          } else if (val.matches("([01][0-9]|2[0-3]):[0-5][0-9]")) {
            state.setRestartTime(val);
          } else {
            throw new UserException("Uhrzeit als HH:mm, z. B. 05:00 – oder off");
          }
        }
        case "reserve" -> {
          int mb = MinecraftVersions.parseRamMb(val);
          if (mb < 0 || mb > 8192) {
            throw new UserException("reserve muss zwischen 0M und 8G liegen.");
          }
          state.setRamReserve(mb);
        }
        case "idle" -> {
          int v = Integer.parseInt(val.replace("min", ""));
          if (v < 0 || v > 1440) {
            throw new UserException("idle muss zwischen 0 und 1440 Minuten liegen.");
          }
          state.setSettings(null, null, null, v);
        }
        default -> throw new UserException("Unbekannt: " + key + ". " + usage);
      }
    } catch (NumberFormatException e) {
      throw new UserException("'" + val + "' ist keine Zahl.");
    }
    mgr.applySettings(state.applyTo(baseSettings));
    src.sendRichMessage(Msg.ok(key + " = " + Msg.esc(val) + " gespeichert und aktiv."));
  }

  static String hostText() {
    HostStats.Mem m = HostStats.memory();
    return m == null ? "unbekannt" : HostStats.gb(m.availableMb()) + " frei von " + HostStats.gb(m.totalMb());
  }

  private void motd(CommandSource src, String[] a) {
    if (a.length < 2) {
      throw new UserException("Benutzung: /mc motd <text> oder /mc motd reset");
    }
    String text = String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length));
    if (text.equalsIgnoreCase("reset")) {
      state.setMotd(null);
      src.sendRichMessage(Msg.ok("MOTD zurückgesetzt (velocity.toml)."));
      return;
    }
    if (text.length() > 300) {
      throw new UserException("MOTD ist zu lang (max. 300 Zeichen).");
    }
    state.setMotd(text);
    src.sendRichMessage(Msg.ok("MOTD gesetzt: ") );
    src.sendRichMessage(text);
  }

  private void op(CommandSource src, String[] a) {
    String usage = "/mc op <server> <spieler>";
    String server = arg(a, 1, usage);
    String player = playerArg(a, 2, usage);
    if (server.equals(mgr.settings().lobbyServer())) {
      throw new UserException("OP in der Lobby vergibst du im Admin-Menü (Spieler & Rechte).");
    }
    mgr.op(server, player).whenComplete((res, err) -> src.sendRichMessage(err == null
        ? Msg.ok(server + ": " + Msg.esc(res)) : Msg.error(Msg.describe(err))));
  }

  // ---------------------------------------------------------------- Discord

  private volatile DiscordBot discordRef;

  public void setDiscord(DiscordBot d) {
    this.discordRef = d;
  }

  private void discord(CommandSource src, String[] a) {
    DiscordBot d = discordRef;
    if (d == null) {
      throw new UserException("Discord ist nicht initialisiert.");
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "reload" -> src.sendRichMessage(Msg.info(Msg.esc(d.reload())));
      case "test" -> {
        d.event("👋 Testnachricht von mcnet (" + DiscordBot.md(who(src)) + ")", null);
        src.sendRichMessage(Msg.info("Testnachricht geschickt. Status: " + Msg.esc(d.statusText())));
      }
      default -> src.sendRichMessage(Msg.info("Discord: " + Msg.esc(d.statusText())
          + " · Befehle: /mc discord reload|test"));
    }
  }

  // ---------------------------------------------------------------- Netzwerk-Chat pro Server

  private void chat(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    if (op.equals("on") || op.equals("off")) {
      String server = arg(a, 2, "/mc chat on|off <server>");
      if (mgr.get(server) == null && !server.equals(mgr.settings().lobbyServer())) {
        throw new UserException("Server '" + server + "' gibt es nicht.");
      }
      state.setChatExcluded(server, op.equals("off"));
      src.sendRichMessage(Msg.ok(server + (op.equals("off")
          ? " ist jetzt vom Netzwerk-Chat getrennt." : " ist wieder im Netzwerk-Chat.")));
      return;
    }
    List<String> ex = state.chatExcluded();
    src.sendRichMessage(Msg.info("Netzwerk-Chat ausgeschaltet für: <white>"
        + (ex.isEmpty() ? "–" : String.join(", ", ex)) + "</white>"));
    src.sendRichMessage(Msg.info("Ändern: /mc chat on|off \\<server>"));
  }

  // ---------------------------------------------------------------- wizard (Chat-Variante der Setup-GUI)

  private void wizard(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    java.util.UUID id = p.getUniqueId();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "show";
    CreateWizard.Draft d = drafts.computeIfAbsent(id, k -> new CreateWizard.Draft(mgr.settings().defaultRam()));
    switch (op) {
      case "show" -> { }
      case "cancel" -> {
        drafts.remove(id);
        p.sendRichMessage(Msg.info("Abgebrochen."));
        return;
      }
      case "create" -> {
        if (d.name.isEmpty()) {
          throw new UserException("Bitte zuerst einen Namen setzen.");
        }
        drafts.remove(id);
        String[] args = d.toCreateArgs();
        create(p, args);
        String[] e = auditEntry("create", args);
        audit(p, e[0], e[1], e[2]);
        return;
      }
      default -> {
        String value = a.length > 2 ? a[2] : "";
        d.set(op, value);
      }
    }
    send(p, CreateWizard.render(d, mgr.settings()));
  }

  // ---------------------------------------------------------------- tab completion

  @Override
  public List<String> suggest(Invocation inv) {
    String[] a = inv.arguments();
    CommandSource src = inv.source();
    if (a.length <= 1) {
      List<String> subs = new ArrayList<>(PUBLIC_SUBS);
      if (isStaff(src)) {
        subs.addAll(STAFF_SUBS);
      }
      if (isAdmin(src)) {
        subs.addAll(ADMIN_SUBS);
      }
      return filter(subs, a.length == 0 ? "" : a[0]);
    }
    String sub = a[0].toLowerCase(Locale.ROOT);
    String last = a[a.length - 1];
    if (sub.equals("stats") || sub.equals("stat")) {
      return suggestStats(src, a);
    }
    if (a.length == 2 && NAME_SUBS.contains(sub)) {
      return filter(mgr.all().stream().map(s -> s.name).toList(), last);
    }
    if (sub.equals("create") && isAdmin(src)) {
      if (a.length == 3) {
        List<String> types = new ArrayList<>();
        for (ServerType t : ServerType.values()) {
          types.add(t.id());
        }
        types.add("vanilla");
        return filter(types, last);
      }
      List<String> opts = new ArrayList<>(List.of("ram=", "seed=", "mode=", "difficulty=",
          "level=", "modrinth=", "java=", "hardcore=", "pvp=", "view=", "maxplayers=",
          "pack=curseforge:", "pack=modrinth:", "loader=neoforge", "loader=forge", "loader=fabric"));
      if (a.length == 4) {
        opts.addAll(0, VERSION_HINTS);
      }
      return filter(opts, last);
    }
    if (sub.equals("delete") && a.length == 3) {
      return filter(List.of("confirm"), last);
    }
    if (isStaff(src) && STAFF_SUBS.contains(sub)) {
      return suggestModeration(sub, a);
    }
    if (sub.equals("report") && a.length == 2) {
      return filter(onlineNames(), last);
    }
    if (isAdmin(src)) {
      if (sub.equals("maintenance") && a.length == 2) {
        List<String> o = new ArrayList<>(List.of("on", "off", "status"));
        o.addAll(mgr.all().stream().map(s -> s.name).toList());
        return filter(o, last);
      }
      if (sub.equals("pregen") && a.length == 3) {
        return filter(List.of("stop"), last);
      }
      if (sub.equals("backup") && a.length == 3) {
        return filter(List.of("list", "restore", "auto"), last);
      }
      if (sub.equals("backup") && a.length == 4 && a[2].equalsIgnoreCase("auto")) {
        return filter(List.of("on", "off"), last);
      }
      if (sub.equals("backups") && a.length == 2) {
        return filter(List.of("schedule", "node", "now"), last);
      }
      if (sub.equals("backups") && a.length == 3 && a[1].equalsIgnoreCase("node")) {
        List<String> ns = new ArrayList<>(List.of("default"));
        mgr.nodes().all().forEach(n -> ns.add(n.name));
        return filter(ns, last);
      }
      if (sub.equals("maintenance") && a.length == 3 && !has(a, 1, "on", "off")) {
        return filter(List.of("on", "off"), last);
      }
      if (sub.equals("maintenance") && ((a.length == 3 && has(a, 1, "on")) || (a.length == 4 && has(a, 2, "on")))) {
        return filter(List.of("30m", "1h", "2h", "18:00"), last);
      }
      if (sub.equals("setup") && a.length == 2) {
        return filter(List.of("show", "hide", "reset"), last);
      }
      if (sub.equals("livemap") && a.length == 2) {
        return filter(mgr.all().stream().map(s -> s.name).toList(), last);
      }
      if (sub.equals("livemap") && a.length == 3) {
        return filter(List.of("on", "off", "render", "info"), last);
      }
      if (sub.equals("team") && a.length == 2) {
        return filter(List.of("add", "remove", "list"), last);
      }
      if ((sub.equals("whitelist") || sub.equals("wl")) && a.length == 2) {
        return filter(List.of("on", "off", "add", "remove", "list"), last);
      }
      if ((sub.equals("whitelist") || sub.equals("wl")) && a.length == 3 && a[1].equalsIgnoreCase("remove")) {
        return filter(state.whitelistNames(), last);
      }
      if (sub.equals("admins") && a.length == 2) {
        return filter(List.of("add", "remove", "list"), last);
      }
      if (sub.equals("set") && a.length == 2) {
        return filter(List.of("maxrunning", "defaultram", "maxram", "idle", "reserve", "restart", "address"), last);
      }
      if (sub.equals("chat") && a.length == 2) {
        return filter(List.of("on", "off", "list"), last);
      }
      if (sub.equals("chat") && a.length == 3) {
        List<String> names = new ArrayList<>(mgr.all().stream().map(s -> s.name).toList());
        names.add(mgr.settings().lobbyServer());
        return filter(names, last);
      }
      if (sub.equals("op") && a.length == 2) {
        return filter(mgr.all().stream().map(s -> s.name).toList(), last);
      }
    }
    return List.of();
  }

  private List<String> onlineNames() {
    return proxy.getAllPlayers().stream().map(Player::getUsername).toList();
  }

  /** Tab-Vervollständigung für /mc ban … und die Kurzbefehle. */
  List<String> suggestModeration(String sub, String[] a) {
    String last = a[a.length - 1];
    if (a.length == 2) {
      if (sub.equals("reports")) {
        return filter(List.of("all", "close", "tp"), last);
      }
      return filter(onlineNames(), last);
    }
    if (a.length == 3 && (sub.equals("ban") || sub.equals("mute"))) {
      return filter(List.of("30m", "1h", "1d", "3d", "7d", "30d", "dauerhaft"), last);
    }
    return List.of();
  }

  private static List<String> filter(List<String> options, String prefix) {
    String p = prefix.toLowerCase(Locale.ROOT);
    return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(p)).toList();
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
        return staffOnly ? self.suggestModeration(sub, full)
            : full.length == 2 ? filter(self.onlineNames(), full[1]) : List.of();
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
        parent.lobby(inv.source());
      } catch (UserException e) {
        inv.source().sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
      }
    }
  }
}
