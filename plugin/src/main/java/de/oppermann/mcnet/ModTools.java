package de.oppermann.mcnet;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/**
 * Wartungsmodus, Moderation (Bann, Mute, Kick, Verwarnung, Reports, Moderatoren)
 * und die Protokoll-Ansicht im Spiel. Wird von /mc und den Kurzbefehlen (/ban …) genutzt.
 */
final class ModTools {

  static final long REPORT_COOLDOWN_MS = 60_000;

  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;
  private final McCommand mc;
  final Moderation mod;
  final AuditLog audit;
  private volatile Discord discord;
  private volatile Consumer<Player> lobbyRefresh = p -> { };

  ModTools(ProxyServer proxy, ServerManager mgr, NetworkState state, McCommand mc, Moderation mod, AuditLog audit) {
    this.proxy = proxy;
    this.mgr = mgr;
    this.state = state;
    this.mc = mc;
    this.mod = mod;
    this.audit = audit;
  }

  void setDiscord(Discord d) {
    this.discord = d;
  }

  /** Lobby soll die Infos eines Spielers neu laden (z. B. nach einem Mute). */
  void setLobbyRefresh(Consumer<Player> r) {
    this.lobbyRefresh = r;
  }

  private void event(String text) {
    Discord d = discord;
    if (d != null) {
      d.event(text, null);
    }
  }

  static Component mm(String miniMessage) {
    return MiniMessage.miniMessage().deserialize(miniMessage, new TagResolver[0]);
  }

  // ---------------------------------------------------------------- Zeit

  ZoneId zone() {
    try {
      String tz = mgr.settings() == null ? null : mgr.settings().timezone();
      return tz == null || tz.isBlank() ? ZoneId.systemDefault() : ZoneId.of(tz);
    } catch (RuntimeException e) {
      return ZoneId.systemDefault();
    }
  }

  /** "bis 18:00", "bis 12.12. 18:00" oder "bis auf Weiteres". */
  String until(long t) {
    if (t <= 0) {
      return "bis auf Weiteres";
    }
    ZonedDateTime z = Instant.ofEpochMilli(t).atZone(zone());
    ZonedDateTime now = ZonedDateTime.now(zone());
    String time = z.format(DateTimeFormatter.ofPattern("HH:mm"));
    return z.toLocalDate().equals(now.toLocalDate()) ? "bis " + time
        : "bis " + z.format(DateTimeFormatter.ofPattern("dd.MM.")) + " " + time;
  }

  String date(long t) {
    return Instant.ofEpochMilli(t).atZone(zone()).format(DateTimeFormatter.ofPattern("dd.MM.yy HH:mm"));
  }

  /** "18:00" (nächstes Mal), "2h", "30m", "1d" → Zeitpunkt; "dauerhaft" → 0; sonst -1. */
  long parseUntil(String token, long now) {
    if (token == null) {
      return -1;
    }
    if (token.matches("([01]?[0-9]|2[0-3]):[0-5][0-9]")) {
      LocalTime lt = LocalTime.parse(token.length() == 4 ? "0" + token : token);
      ZonedDateTime z = ZonedDateTime.now(zone()).with(lt).withSecond(0).withNano(0);
      if (z.toInstant().toEpochMilli() <= now) {
        z = z.plusDays(1);
      }
      return z.toInstant().toEpochMilli();
    }
    long d = Moderation.parseDuration(token);
    return d < 0 ? -1 : d == 0 ? 0 : now + d;
  }

  private static String rest(String[] a, int from) {
    return a.length <= from ? "" : String.join(" ", Arrays.copyOfRange(a, from, a.length)).strip();
  }

  private static String who(CommandSource src) {
    return src instanceof Player p ? p.getUsername() : src instanceof WebSource w ? w.name() : "Konsole";
  }

  // ---------------------------------------------------------------- Team benachrichtigen

  private void notifyStaff(String message, CommandSource except) {
    for (Player p : proxy.getAllPlayers()) {
      if (p != except && mc.isStaff(p)) {
        p.sendRichMessage(message);
      }
    }
  }

  // ================================================================ Wartung

  void maintenance(CommandSource src, String[] a) {
    long now = System.currentTimeMillis();
    if (a.length < 2 || a[1].equalsIgnoreCase("status") || a[1].equalsIgnoreCase("list")) {
      NetworkState.Maint net = state.maintenance(null);
      src.sendRichMessage(Msg.info("Netzwerk: " + (net == null ? "<green>offen</green>"
          : "<red>Wartung</red> <white>" + until(net.until()) + "</white>"
              + (net.reason() == null ? "" : " · " + Msg.esc(net.reason())))));
      var servers = state.serverMaintenance();
      if (servers.isEmpty()) {
        src.sendRichMessage(Msg.info("Keine Server in Wartung."));
      }
      servers.forEach((name, m) -> src.sendRichMessage(" <red>⚠</red> <white>" + name + "</white> <gray>"
          + until(m.until()) + (m.reason() == null ? "" : " · " + Msg.esc(m.reason())) + "</gray>"));
      src.sendRichMessage(Msg.info("<click:suggest_command:'/mc maintenance on '><aqua>/mc maintenance on [18:00|2h] [grund]</aqua></click> "
          + "oder <aqua>/mc maintenance \\<server> on …</aqua>"));
      return;
    }
    String server = null;
    int opIdx = 1;
    String first = a[1].toLowerCase(Locale.ROOT);
    if (!first.equals("on") && !first.equals("off") && !first.equals("an") && !first.equals("aus")) {
      server = first;
      if (mgr.get(server) == null) {
        if (server.equals(mgr.settings().lobbyServer())) {
          throw new UserException("Für die Lobby gilt die Wartung des ganzen Netzwerks: /mc maintenance on");
        }
        throw new UserException("Server '" + server + "' gibt es nicht.");
      }
      opIdx = 2;
    }
    if (a.length <= opIdx) {
      throw new UserException("Benutzung: /mc maintenance " + (server == null ? "" : server + " ") + "on|off [18:00|2h] [grund]");
    }
    String op = a[opIdx].toLowerCase(Locale.ROOT);
    boolean on = op.equals("on") || op.equals("an");
    if (!on && !op.equals("off") && !op.equals("aus")) {
      throw new UserException("on oder off?");
    }
    String what = server == null ? "Das Netzwerk" : server;
    if (!on) {
      NetworkState.Maint old = state.setMaintenance(server, null);
      if (old == null) {
        src.sendRichMessage(Msg.info(what + " war nicht in Wartung."));
        return;
      }
      src.sendRichMessage(Msg.ok("Wartung beendet – " + what + " ist wieder offen."));
      event("✅ Wartung beendet: **" + Discord.md(server == null ? "Netzwerk" : server) + "** ist wieder offen");
      return;
    }
    long until = 0;
    int reasonFrom = opIdx + 1;
    if (a.length > opIdx + 1) {
      long u = parseUntil(a[opIdx + 1], now);
      if (u >= 0) {
        until = u;
        reasonFrom++;
      }
    }
    String reason = rest(a, reasonFrom);
    if (reason.length() > 120) {
      throw new UserException("Grund ist zu lang (max. 120 Zeichen).");
    }
    NetworkState.Maint m = new NetworkState.Maint(now, until, reason.isEmpty() ? null : reason, who(src));
    state.setMaintenance(server, m);
    int moved = 0;
    if (server == null) {
      Component screen = mm(maintenanceScreen(m));
      for (Player p : proxy.getAllPlayers()) {
        if (!mc.isStaff(p)) {
          p.disconnect(screen);
          moved++;
        }
      }
    } else {
      ManagedServer s = mgr.get(server);
      Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
      if (s != null && s.registered != null) {
        for (Player p : new ArrayList<>(s.registered.getPlayersConnected())) {
          if (!mc.isStaff(p)) {
            p.sendRichMessage(Msg.info("<white>" + server + "</white> geht in Wartung – ab in die Lobby."));
            lobby.ifPresent(l -> p.createConnectionRequest(l).fireAndForget());
            moved++;
          }
        }
      }
    }
    src.sendRichMessage(Msg.ok(what + " ist jetzt in Wartung (" + until(until) + ")."
        + (moved > 0 ? " " + moved + " Spieler " + (server == null ? "getrennt" : "in die Lobby geschickt") + "." : "")
        + " Admins und Moderatoren kommen weiter rein."));
    event("🛠 Wartung: **" + Discord.md(server == null ? "Netzwerk" : server) + "** " + until(until)
        + (m.reason() == null ? "" : " – " + Discord.md(m.reason())));
  }

  String maintenanceScreen(NetworkState.Maint m) {
    return "<gold><b>Wartungsarbeiten</b></gold>\n\n<gray>Das Netzwerk ist gerade in Wartung – <white>"
        + until(m.until()) + "</white>.</gray>"
        + (m.reason() == null ? "" : "\n<gray>Grund: <white>" + Msg.esc(m.reason()) + "</white></gray>")
        + "\n\n<dark_gray>Bitte später nochmal versuchen.</dark_gray>";
  }

  /** Text für die Serverliste während der Wartung (oder null). */
  String maintenanceMotd() {
    NetworkState.Maint m = state.maintenance(null);
    if (m == null) {
      return null;
    }
    return "<red><b>⚠ Wartung</b></red> <gray>" + until(m.until()) + "</gray>\n<gray>"
        + (m.reason() == null ? "Gleich geht's weiter." : Msg.esc(m.reason())) + "</gray>";
  }

  /** Abgelaufene Wartungen beenden (alle 30 s). */
  void tick() {
    for (String k : state.expireMaintenance(System.currentTimeMillis())) {
      String what = k.isEmpty() ? "Netzwerk" : k;
      audit.record(AuditLog.SYSTEM, AuditLog.SYSTEM, "maintenance off", what, "Zeit abgelaufen");
      event("✅ Wartung beendet: **" + Discord.md(what) + "** ist wieder offen");
    }
  }

  /** Beim Login: Bann oder Netzwerk-Wartung? Liefert den Text für den Trennbildschirm oder null. */
  String loginDenial(Player p) {
    long now = System.currentTimeMillis();
    mod.seen(p.getUniqueId(), p.getUsername());
    if (!mc.isAdmin(p)) {
      Moderation.Punishment ban = mod.active(Moderation.BAN, p.getUniqueId(), p.getUsername(), now);
      if (ban != null) {
        return banScreen(ban, now);
      }
    }
    NetworkState.Maint m = state.maintenance(null);
    if (m != null && !mc.isStaff(p)) {
      return maintenanceScreen(m);
    }
    return null;
  }

  /** Darf der Spieler auf den Server (Wartung)? Liefert die Meldung oder null. */
  String serverDenial(Player p, String server) {
    NetworkState.Maint m = state.maintenance(server);
    if (m == null || mc.isStaff(p)) {
      return null;
    }
    return Msg.error("<white>" + server + "</white> ist gerade in Wartung (" + until(m.until()) + ")"
        + (m.reason() == null ? "" : ": " + Msg.esc(m.reason())) + ".");
  }

  // ================================================================ Moderation

  String banScreen(Moderation.Punishment p, long now) {
    return "<red><b>Du bist aus dem Netzwerk gebannt</b></red>\n\n"
        + "<gray>Grund: <white>" + (p.reason == null ? "–" : Msg.esc(p.reason)) + "</white></gray>\n"
        + "<gray>Dauer: <white>" + (p.permanent() ? "dauerhaft" : Moderation.remaining(p, now) + " (" + until(p.until) + ")")
        + "</white></gray>\n<gray>Von: <white>" + Msg.esc(p.by) + "</white></gray>";
  }

  private String kickScreen(Moderation.Punishment p) {
    return "<gold><b>Du wurdest vom Netzwerk geworfen</b></gold>\n\n"
        + "<gray>Grund: <white>" + (p.reason == null ? "–" : Msg.esc(p.reason)) + "</white></gray>\n"
        + "<gray>Von: <white>" + Msg.esc(p.by) + "</white></gray>";
  }

  private String warnText(Moderation.Punishment p) {
    return "<red><b>⚠ Verwarnung</b></red> <gray>von " + Msg.esc(p.by) + ":</gray> <white>"
        + Msg.esc(p.reason) + "</white>";
  }

  /** Stummgeschaltet? Liefert den Hinweis für den Spieler oder null. */
  String muteText(Player p) {
    long now = System.currentTimeMillis();
    Moderation.Punishment m = mod.active(Moderation.MUTE, p.getUniqueId(), p.getUsername(), now);
    if (m == null) {
      return null;
    }
    return Msg.error("Du bist stummgeschaltet (" + Moderation.remaining(m, now) + ")"
        + (m.reason == null ? "" : ": " + Msg.esc(m.reason)) + ".");
  }

  Moderation.Punishment activeMute(Player p) {
    return mod.active(Moderation.MUTE, p.getUniqueId(), p.getUsername(), System.currentTimeMillis());
  }

  /** Nach dem Login: ungesehene Verwarnungen zeigen, Team auf offene Reports hinweisen. */
  void onJoin(Player p) {
    for (Moderation.Punishment w : mod.takeUnseenWarnings(p.getUniqueId(), p.getUsername())) {
      p.sendRichMessage(warnText(w) + " <dark_gray>(" + date(w.at) + ")</dark_gray>");
    }
    if (mc.isStaff(p)) {
      int open = mod.openReports().size();
      if (open > 0) {
        p.sendRichMessage(Msg.info("<gold>" + open + " offene" + (open == 1 ? "r Report" : " Reports")
            + "</gold> – <click:run_command:'/mc reports'><aqua>[anzeigen]</aqua></click>"));
      }
    }
  }

  private String target(String[] a, String usage) {
    if (a.length < 2 || !McCommand.PLAYER_NAME.matcher(a[1]).matches()) {
      throw new UserException("Benutzung: " + usage);
    }
    Optional<Player> online = proxy.getPlayer(a[1]);
    return online.map(Player::getUsername).orElse(mod.displayName(a[1]));
  }

  private void checkAllowed(CommandSource src, String target, String verb) {
    if (src instanceof Player p && p.getUsername().equalsIgnoreCase(target)) {
      throw new UserException("Du kannst dich nicht selbst " + verb + ".");
    }
    if (mc.isAdminName(target)) {
      throw new UserException(target + " ist Admin und kann nicht " + verb + " werden.");
    }
    if (mod.isMod(target) && !mc.isAdmin(src)) {
      throw new UserException("Moderatoren können nur Admins " + verb + ".");
    }
  }

  /** /mc ban|mute|kick|warn <spieler> [dauer] [grund…] */
  void punish(CommandSource src, String type, String[] a) {
    long now = System.currentTimeMillis();
    String verb = switch (type) {
      case Moderation.BAN -> "bannen";
      case Moderation.MUTE -> "stummschalten";
      case Moderation.KICK -> "kicken";
      default -> "verwarnen";
    };
    boolean timed = type.equals(Moderation.BAN) || type.equals(Moderation.MUTE);
    String usage = "/" + type + " <spieler>" + (timed ? " [30m|2h|3d|dauerhaft]" : "")
        + (type.equals(Moderation.WARN) ? " <grund>" : " [grund]");
    String name = target(a, usage);
    checkAllowed(src, name, verb);
    long duration = 0;
    int reasonFrom = 2;
    if (timed && a.length > 2) {
      long d = Moderation.parseDuration(a[2]);
      if (d >= 0) {
        duration = d;
        reasonFrom = 3;
      }
    }
    String reason = rest(a, reasonFrom);
    if (reason.length() > 200) {
      throw new UserException("Grund ist zu lang (max. 200 Zeichen).");
    }
    if (type.equals(Moderation.WARN) && reason.isEmpty()) {
      throw new UserException("Eine Verwarnung braucht einen Grund: /warn " + name + " <grund>");
    }
    Optional<Player> online = proxy.getPlayer(name);
    if (type.equals(Moderation.KICK) && online.isEmpty()) {
      throw new UserException(name + " ist nicht online.");
    }
    String server = online.flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName()).orElse(null);
    Moderation.Punishment p = mod.add(type, name, online.map(Player::getUniqueId).orElse(null), reason, who(src),
        now, duration, server);
    String dur = timed ? (p.permanent() ? "dauerhaft" : Moderation.formatDuration(duration)) : null;
    String reasonText = p.reason == null ? "" : ": " + Msg.esc(p.reason);
    switch (type) {
      case Moderation.BAN -> online.ifPresent(pl -> pl.disconnect(mm(banScreen(p, now))));
      case Moderation.KICK -> online.ifPresent(pl -> pl.disconnect(mm(kickScreen(p))));
      case Moderation.MUTE -> online.ifPresent(pl -> {
        pl.sendRichMessage(Msg.error("Du wurdest stummgeschaltet (" + dur + ")" + reasonText + "."));
        lobbyRefresh.accept(pl);
      });
      default -> online.ifPresent(pl -> {
        pl.sendRichMessage(warnText(p));
        mod.markNotified(p);
      });
    }
    String done = switch (type) {
      case Moderation.BAN -> "gebannt";
      case Moderation.MUTE -> "stummgeschaltet";
      case Moderation.KICK -> "gekickt";
      default -> "verwarnt";
    };
    String tail = " " + done + (dur == null ? "" : " (" + dur + ")") + reasonText;
    src.sendRichMessage(Msg.ok("<white>" + name + "</white> wurde" + tail
        + (online.isEmpty() && !type.equals(Moderation.KICK) ? " <gray>(gerade offline)</gray>" : "")));
    notifyStaff(Msg.info("<white>" + name + "</white> wurde von " + Msg.esc(who(src)) + tail), src);
    String icon = switch (type) {
      case Moderation.BAN -> "🔨";
      case Moderation.MUTE -> "🔇";
      case Moderation.KICK -> "👢";
      default -> "⚠️";
    };
    event(icon + " **" + Discord.md(name) + "** wurde von " + Discord.md(who(src)) + " " + done
        + (dur == null ? "" : " (" + dur + ")") + (p.reason == null ? "" : ": " + Discord.md(p.reason)));
  }

  /** /mc unban|unmute <spieler> */
  void lift(CommandSource src, String type, String[] a) {
    String name = target(a, "/" + (type.equals(Moderation.BAN) ? "unban" : "unmute") + " <spieler>");
    Moderation.Punishment p = mod.lift(type, name, who(src), System.currentTimeMillis());
    if (p == null) {
      throw new UserException(name + " ist nicht " + (type.equals(Moderation.BAN) ? "gebannt" : "stummgeschaltet") + ".");
    }
    String done = type.equals(Moderation.BAN) ? "entbannt" : "nicht mehr stummgeschaltet";
    src.sendRichMessage(Msg.ok(p.name + " ist " + done + "."));
    notifyStaff(Msg.info("<white>" + p.name + "</white> ist " + done + " (von " + Msg.esc(who(src)) + ")."), src);
    if (type.equals(Moderation.MUTE)) {
      proxy.getPlayer(p.name).ifPresent(pl -> {
        pl.sendRichMessage(Msg.ok("Du darfst wieder schreiben."));
        lobbyRefresh.accept(pl);
      });
    }
    event((type.equals(Moderation.BAN) ? "🔓 **" : "🔊 **") + Discord.md(p.name) + "** ist " + done
        + " (von " + Discord.md(who(src)) + ")");
  }

  /** /mc history <spieler> */
  void history(CommandSource src, String[] a) {
    String name = target(a, "/history <spieler>");
    long now = System.currentTimeMillis();
    List<Moderation.Punishment> h = mod.history(name);
    src.sendRichMessage(Msg.info("Verlauf von <white>" + name + "</white>: " + (h.isEmpty() ? "sauber ✔" : h.size() + " Einträge")));
    int n = 0;
    for (Moderation.Punishment p : h) {
      if (n++ >= 12) {
        src.sendRichMessage(" <dark_gray>… ältere im Dashboard (Moderation)</dark_gray>");
        break;
      }
      String status = "";
      if (p.type.equals(Moderation.BAN) || p.type.equals(Moderation.MUTE)) {
        status = p.isActive(now) ? " <red>[aktiv, " + Moderation.remaining(p, now) + "]</red>"
            : p.liftedAt != 0 ? " <gray>[aufgehoben von " + Msg.esc(p.liftedBy) + "]</gray>" : " <dark_gray>[abgelaufen]</dark_gray>";
      }
      String dur = (p.type.equals(Moderation.BAN) || p.type.equals(Moderation.MUTE))
          ? " " + (p.permanent() ? "dauerhaft" : Moderation.formatDuration(p.until - p.at)) : "";
      src.sendRichMessage(" <gray>" + date(p.at) + "</gray> <white>" + Moderation.typeLabel(p.type) + dur
          + "</white> <gray>von " + Msg.esc(p.by) + (p.reason == null ? "" : ": " + Msg.esc(p.reason)) + "</gray>" + status);
    }
  }

  // ---------------------------------------------------------------- Reports

  /** /report <spieler> <grund…> – für alle Spieler. */
  void report(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    String name = target(a, "/report <spieler> <grund>");
    if (name.equalsIgnoreCase(p.getUsername())) {
      throw new UserException("Du kannst dich nicht selbst melden.");
    }
    String reason = rest(a, 2);
    if (reason.length() < 3) {
      throw new UserException("Bitte kurz sagen, was los ist: /report " + name + " <grund>");
    }
    if (reason.length() > 200) {
      throw new UserException("Grund ist zu lang (max. 200 Zeichen).");
    }
    long now = System.currentTimeMillis();
    if (now - mod.lastReportBy(p.getUsername()) < REPORT_COOLDOWN_MS && !mc.isStaff(p)) {
      throw new UserException("Bitte warte kurz bis zum nächsten Report.");
    }
    String server = proxy.getPlayer(name).flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName())
        .orElse(p.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse(null));
    Moderation.Report r = mod.addReport(p.getUsername(), name, server, reason, now);
    long staffOnline = proxy.getAllPlayers().stream().filter(x -> x != p && mc.isStaff(x)).count();
    p.sendRichMessage(Msg.ok("Danke! Dein Report #" + r.id + " ist beim Team angekommen."
        + (staffOnline == 0 ? " <gray>Gerade ist niemand online – er wartet im Dashboard.</gray>" : "")));
    notifyStaff(Msg.PREFIX + "<gold>🚩 Report #" + r.id + "</gold> <white>" + p.getUsername() + "</white> <gray>meldet</gray> <white>"
        + r.target + "</white>" + (server == null ? "" : " <gray>(" + server + ")</gray>") + "<gray>:</gray> "
        + Msg.esc(reason) + " <click:run_command:'/mc reports tp " + r.id + "'><aqua>[hin]</aqua></click>"
        + " <click:run_command:'/mc history " + r.target + "'><aqua>[Verlauf]</aqua></click>"
        + " <click:run_command:'/mc reports close " + r.id + "'><green>[erledigt]</green></click>", p);
    event("🚩 Report #" + r.id + ": **" + Discord.md(p.getUsername()) + "** meldet **" + Discord.md(r.target) + "**"
        + (server == null ? "" : " (" + Discord.md(server) + ")") + ": " + Discord.md(reason));
  }

  /** /mc reports [all|close <id> [notiz]|tp <id>] */
  void reports(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "open";
    long now = System.currentTimeMillis();
    switch (op) {
      case "close", "done", "erledigt" -> {
        int id = reportId(a);
        Moderation.Report r = mod.closeReport(id, who(src), rest(a, 3), now);
        if (r == null) {
          throw new UserException("Report #" + id + " gibt es nicht oder er ist schon erledigt.");
        }
        src.sendRichMessage(Msg.ok("Report #" + id + " erledigt."));
        notifyStaff(Msg.info("Report #" + id + " wurde von " + Msg.esc(who(src)) + " erledigt."), src);
        proxy.getPlayer(r.reporter).ifPresent(rp -> rp.sendRichMessage(Msg.ok("Dein Report #" + id + " über "
            + r.target + " wurde bearbeitet. Danke!")));
      }
      case "tp", "hin" -> {
        int id = reportId(a);
        Moderation.Report r = mod.report(id);
        if (r == null) {
          throw new UserException("Report #" + id + " gibt es nicht.");
        }
        if (!(src instanceof Player p)) {
          throw new UserException("Nur im Spiel.");
        }
        Optional<String> where = proxy.getPlayer(r.target).flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName());
        String server = where.orElse(r.server);
        if (server == null) {
          throw new UserException(r.target + " ist nicht online.");
        }
        p.sendRichMessage(Msg.info("Zu <white>" + server + "</white> …" + (where.isEmpty() ? " (" + r.target + " ist gerade offline)" : "")));
        mc.dispatch(p, new String[] {"join", server});
      }
      default -> {
        boolean all = op.equals("all") || op.equals("alle");
        List<Moderation.Report> list = all ? mod.recentReports(10) : mod.openReports();
        src.sendRichMessage(Msg.info((all ? "Letzte Reports" : "Offene Reports") + ": " + (list.isEmpty() ? "keine ✔" : list.size())));
        int n = 0;
        for (Moderation.Report r : list) {
          if (n++ >= 10) {
            src.sendRichMessage(" <dark_gray>… weitere im Dashboard</dark_gray>");
            break;
          }
          src.sendRichMessage(" <gold>#" + r.id + "</gold> <gray>" + date(r.at) + "</gray> <white>" + Msg.esc(r.target)
              + "</white> <gray>← " + Msg.esc(r.reporter) + (r.server == null ? "" : " auf " + r.server) + ": "
              + Msg.esc(r.reason) + "</gray>"
              + (r.open() ? " <click:run_command:'/mc reports tp " + r.id + "'><aqua>[hin]</aqua></click>"
                  + " <click:run_command:'/mc reports close " + r.id + "'><green>[erledigt]</green></click>"
                  : " <dark_gray>✔ " + Msg.esc(r.closedBy) + "</dark_gray>"));
        }
      }
    }
  }

  private static int reportId(String[] a) {
    if (a.length < 3) {
      throw new UserException("Benutzung: /mc reports " + a[1] + " <nummer>");
    }
    try {
      return Integer.parseInt(a[2].replace("#", ""));
    } catch (NumberFormatException e) {
      throw new UserException("Report-Nummer muss eine Zahl sein.");
    }
  }

  // ---------------------------------------------------------------- Moderatoren

  /** /mc team [add|remove|list] <spieler> */
  void mods(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        if (a.length < 3 || !McCommand.PLAYER_NAME.matcher(a[2]).matches()) {
          throw new UserException("Benutzung: /mc team add <spieler>");
        }
        String n = proxy.getPlayer(a[2]).map(Player::getUsername).orElse(mod.displayName(a[2]));
        src.sendRichMessage(mod.addMod(n) ? Msg.ok(n + " ist jetzt Moderator.") : Msg.info(n + " ist schon Moderator."));
        proxy.getPlayer(n).ifPresent(pl -> {
          pl.sendRichMessage(Msg.ok("Du bist jetzt Moderator: /ban, /mute, /kick, /warn, /history und /reports."));
          lobbyRefresh.accept(pl);
        });
      }
      case "remove" -> {
        if (a.length < 3 || !McCommand.PLAYER_NAME.matcher(a[2]).matches()) {
          throw new UserException("Benutzung: /mc team remove <spieler>");
        }
        src.sendRichMessage(mod.removeMod(a[2]) ? Msg.ok(a[2] + " ist kein Moderator mehr.") : Msg.error(a[2] + " ist kein Moderator."));
        proxy.getPlayer(a[2]).ifPresent(lobbyRefresh);
      }
      default -> {
        List<String> m = mod.mods();
        src.sendRichMessage(Msg.info("Moderatoren: <white>" + (m.isEmpty() ? "–" : String.join(", ", m)) + "</white>"));
        src.sendRichMessage(Msg.info("Ändern: /mc team add|remove \\<spieler>"));
      }
    }
  }

  /** Neuer Strecken-Rekord im Lobby-Parkour → Discord. */
  void parkourRecord(String player, String course, long ms) {
    event("🏃 **" + Discord.md(player) + "** hat auf **" + Discord.md(course) + "** einen neuen Parkour-Rekord aufgestellt: "
        + formatTime(ms));
  }

  /** 83456 → "1:23.45". */
  static String formatTime(long ms) {
    long cs = ms / 10;
    return String.format(Locale.ROOT, "%d:%02d.%02d", cs / 6000, (cs / 100) % 60, cs % 100);
  }

  // ================================================================ Protokoll im Spiel

  /** /mc log [suchbegriff…] – die letzten 12 passenden Einträge. */
  void auditView(CommandSource src, String[] a) {
    String q = rest(a, 1);
    List<AuditLog.Entry> list = audit.query(q, null, 0, 12);
    src.sendRichMessage(Msg.info("Protokoll" + (q.isEmpty() ? "" : " „" + Msg.esc(q) + "“") + ": "
        + (list.isEmpty() ? "nichts gefunden" : "die letzten " + list.size()) + " <dark_gray>(alles im Dashboard)</dark_gray>"));
    for (int i = list.size() - 1; i >= 0; i--) {
      AuditLog.Entry e = list.get(i);
      src.sendRichMessage(" <gray>" + date(e.t()) + "</gray> <white>" + Msg.esc(e.who()) + "</white> <dark_gray>("
          + Msg.esc(e.via()) + ")</dark_gray> <aqua>" + Msg.esc(e.action()) + "</aqua>"
          + (e.target() == null ? "" : " <white>" + Msg.esc(e.target()) + "</white>")
          + (e.detail() == null ? "" : " <gray>" + Msg.esc(e.detail()) + "</gray>"));
    }
  }
}
