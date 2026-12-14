package de.oppermann.mcnet.moderation;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebCommandSource;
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
public final class ModerationService {

  static final long REPORT_COOLDOWN_MS = 60_000;

  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;
  private final McCommand mc;
  public final ModerationStore mod;
  public final AuditLog audit;
  private volatile DiscordBot discord;
  private volatile Consumer<Player> lobbyRefresh = p -> { };

  public ModerationService(ProxyServer proxy, ServerManager mgr, NetworkState state, McCommand mc, ModerationStore mod, AuditLog audit) {
    this.proxy = proxy;
    this.mgr = mgr;
    this.state = state;
    this.mc = mc;
    this.mod = mod;
    this.audit = audit;
  }

  public void setDiscord(DiscordBot d) {
    this.discord = d;
  }

  /** Lobby soll die Infos eines Spielers neu laden (z. B. nach einem Mute). */
  public void setLobbyRefresh(Consumer<Player> r) {
    this.lobbyRefresh = r;
  }

  private void event(String text) {
    DiscordBot d = discord;
    if (d != null) {
      d.event(text, null);
    }
  }

  public static Component mm(String miniMessage) {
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
  public String until(long t) {
    if (t <= 0) {
      return I18n.tr("moderationservice.bis_auf_weiteres");
    }
    ZonedDateTime z = Instant.ofEpochMilli(t).atZone(zone());
    ZonedDateTime now = ZonedDateTime.now(zone());
    String time = z.format(DateTimeFormatter.ofPattern("HH:mm"));
    return z.toLocalDate().equals(now.toLocalDate()) ? I18n.tr("moderationservice.bis", "time", time)
        : I18n.tr("moderationservice.bis_2", "ofPattern", z.format(DateTimeFormatter.ofPattern("dd.MM.")), "time", time);
  }

  public String date(long t) {
    return Instant.ofEpochMilli(t).atZone(zone()).format(DateTimeFormatter.ofPattern("dd.MM.yy HH:mm"));
  }

  /** "18:00" (nächstes Mal), "2h", "30m", "1d" → Zeitpunkt; "dauerhaft" → 0; sonst -1. */
  public long parseUntil(String token, long now) {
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
    long d = ModerationStore.parseDuration(token);
    return d < 0 ? -1 : d == 0 ? 0 : now + d;
  }

  private static String rest(String[] a, int from) {
    return a.length <= from ? "" : String.join(" ", Arrays.copyOfRange(a, from, a.length)).strip();
  }

  private static String who(CommandSource src) {
    return src instanceof Player p ? p.getUsername() : src instanceof WebCommandSource w ? w.name() : "Konsole";
  }

  // ---------------------------------------------------------------- Team benachrichtigen

  private void notifyStaff(java.util.function.Supplier<String> message, CommandSource except) {
    for (Player p : proxy.getAllPlayers()) {
      if (p != except && mc.isStaff(p)) {
        Languages.run(p, () -> p.sendRichMessage(message.get()));
      }
    }
  }


  // ================================================================ Wartung

  public void maintenance(CommandSource src, String[] a) {
    long now = System.currentTimeMillis();
    if (a.length < 2 || a[1].equalsIgnoreCase("status") || a[1].equalsIgnoreCase("list")) {
      NetworkState.Maint net = state.maintenance(null);
      src.sendRichMessage(Msg.info(I18n.tr("moderationservice.netzwerk", "value", (net == null ? I18n.tr("moderationservice.offen")
          : I18n.tr("moderationservice.wartung", "until", until(net.until()), "value", (net.reason() == null ? "" : " · " + Msg.esc(net.reason())))))));
      var servers = state.serverMaintenance();
      if (servers.isEmpty()) {
        src.sendRichMessage(Msg.info(I18n.tr("moderationservice.keine_server_in_wartung")));
      }
      servers.forEach((name, m) -> src.sendRichMessage(I18n.tr("moderationservice.text", "name", name, "until", until(m.until()), "value", (m.reason() == null ? "" : " · " + Msg.esc(m.reason())))));
      src.sendRichMessage(Msg.info(I18n.tr("moderationservice.mc_maintenance_on_18_00")));
      return;
    }
    String server = null;
    int opIdx = 1;
    String first = a[1].toLowerCase(Locale.ROOT);
    if (!first.equals("on") && !first.equals("off") && !first.equals("an") && !first.equals("aus")) {
      server = first;
      if (mgr.get(server) == null) {
        if (server.equals(mgr.settings().lobbyServer())) {
          throw new UserException(I18n.tr("moderationservice.fuer_lobby_gilt_wartung_des"));
        }
        throw new UserException(I18n.tr("moderationservice.server_gibt_es_nicht", "server", server));
      }
      opIdx = 2;
    }
    if (a.length <= opIdx) {
      throw new UserException(I18n.tr("moderationservice.benutzung_mc_maintenance_on_off", "value", (server == null ? "" : server + " ")));
    }
    String op = a[opIdx].toLowerCase(Locale.ROOT);
    boolean on = op.equals("on") || op.equals("an");
    if (!on && !op.equals("off") && !op.equals("aus")) {
      throw new UserException(I18n.tr("moderationservice.on_oder_off"));
    }
    String what = server == null ? I18n.tr("moderationservice.netzwerk_2") : server;
    if (!on) {
      NetworkState.Maint old = state.setMaintenance(server, null);
      if (old == null) {
        src.sendRichMessage(Msg.info(I18n.tr("moderationservice.war_nicht_in_wartung", "what", what)));
        return;
      }
      src.sendRichMessage(Msg.ok(I18n.tr("moderationservice.wartung_beendet_ist_wieder_offen", "what", what)));
      String srv = server;
      event(I18n.shared(() -> I18n.tr("moderationservice.wartung_beendet_ist_wieder_offen_2", "md", DiscordBot.md(srv == null ? I18n.tr("common.network") : srv))));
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
      throw new UserException(I18n.tr("moderationservice.grund_ist_zu_lang_max"));
    }
    NetworkState.Maint m = new NetworkState.Maint(now, until, reason.isEmpty() ? null : reason, who(src));
    state.setMaintenance(server, m);
    int moved = 0;
    if (server == null) {
      for (Player p : proxy.getAllPlayers()) {
        if (!mc.isStaff(p)) {
          Languages.run(p, () -> p.disconnect(mm(maintenanceScreen(m))));
          moved++;
        }
      }
    } else {
      ManagedServer s = mgr.get(server);
      Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
      if (s != null && s.registered != null) {
        for (Player p : new ArrayList<>(s.registered.getPlayersConnected())) {
          if (!mc.isStaff(p)) {
            String where = server;
            Languages.run(p, () -> p.sendRichMessage(Msg.info(I18n.tr("moderationservice.geht_in_wartung_ab_in", "server",
                where))));
            lobby.ifPresent(l -> p.createConnectionRequest(l).fireAndForget());
            moved++;
          }
        }
      }
    }
    src.sendRichMessage(Msg.ok(I18n.tr("moderationservice.ist_jetzt_in_wartung_admins", "what", what, "until", until(until), "value", (moved > 0 ? I18n.tr("moderationservice.spieler", "moved", moved, "value", (server == null ? I18n.tr("common.disconnected") : I18n.tr("moderationservice.in_lobby_geschickt"))) : ""))));
    String srv = server;
    var end = until;
    event(I18n.shared(() -> I18n.tr("moderationservice.wartung_2", "md", DiscordBot.md(srv == null ? I18n.tr("common.network") : srv), "until", until(end), "value", (m.reason() == null ? "" : " – " + DiscordBot.md(m.reason())))));
  }

  String maintenanceScreen(NetworkState.Maint m) {
    return I18n.tr("moderationservice.wartungsarbeiten_netzwerk_ist_gerade_in", "until", until(m.until()), "value", (m.reason() == null ? "" : I18n.tr("moderationservice.grund", "reason", Msg.esc(m.reason()))));
  }

  /** Text für die Serverliste während der Wartung (oder null). */
  public String maintenanceMotd() {
    NetworkState.Maint m = state.maintenance(null);
    if (m == null) {
      return null;
    }
    return I18n.tr("moderationservice.wartung_3", "until", until(m.until()), "value", (m.reason() == null ? I18n.tr("moderationservice.gleich_geht_s_weiter") : Msg.esc(m.reason())));
  }

  /** Abgelaufene Wartungen beenden (alle 30 s). */
  public void tick() {
    for (String k : state.expireMaintenance(System.currentTimeMillis())) {
      String what = k.isEmpty() ? I18n.tr("common.network") : k;
      audit.record(AuditLog.SYSTEM, AuditLog.SYSTEM, "maintenance off", what, "Zeit abgelaufen");
      event(I18n.shared(() -> I18n.tr("moderationservice.wartung_beendet_ist_wieder_offen_2", "md", DiscordBot.md(what))));
    }
  }

  /** Beim Login: Bann oder Netzwerk-Wartung? Liefert den Text für den Trennbildschirm oder null. */
  public String loginDenial(Player p) {
    long now = System.currentTimeMillis();
    mod.seen(p.getUniqueId(), p.getUsername());
    if (!mc.isAdmin(p)) {
      ModerationStore.Punishment ban = mod.active(ModerationStore.BAN, p.getUniqueId(), p.getUsername(), now);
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
  public String serverDenial(Player p, String server) {
    NetworkState.Maint m = state.maintenance(server);
    if (m == null || mc.isStaff(p)) {
      return null;
    }
    return Msg.error(I18n.tr("moderationservice.ist_gerade_in_wartung", "server", server, "until", until(m.until()), "value", (m.reason() == null ? "" : ": " + Msg.esc(m.reason()))));
  }

  // ================================================================ Moderation

  String banScreen(ModerationStore.Punishment p, long now) {
    return I18n.tr("moderationservice.du_bist_aus_dem_netzwerk", "value", (p.reason == null ? "–" : Msg.esc(p.reason)), "value2", (p.permanent() ? I18n.tr("common.permanent") : ModerationStore.remaining(p, now) + " (" + until(p.until) + ")"), "by", Msg.esc(p.by));
  }

  private String kickScreen(ModerationStore.Punishment p) {
    return I18n.tr("moderationservice.du_wurdest_vom_netzwerk_geworfen", "value", (p.reason == null ? "–" : Msg.esc(p.reason)), "by", Msg.esc(p.by));
  }

  private String warnText(ModerationStore.Punishment p) {
    return I18n.tr("moderationservice.verwarnung_von", "by", Msg.esc(p.by), "reason", Msg.esc(p.reason));
  }

  /** Stummgeschaltet? Liefert den Hinweis für den Spieler oder null. */
  public String muteText(Player p) {
    long now = System.currentTimeMillis();
    ModerationStore.Punishment m = mod.active(ModerationStore.MUTE, p.getUniqueId(), p.getUsername(), now);
    if (m == null) {
      return null;
    }
    return Msg.error(I18n.tr("moderationservice.du_bist_stummgeschaltet", "remaining", ModerationStore.remaining(m, now), "value", (m.reason == null ? "" : ": " + Msg.esc(m.reason))));
  }

  public ModerationStore.Punishment activeMute(Player p) {
    return mod.active(ModerationStore.MUTE, p.getUniqueId(), p.getUsername(), System.currentTimeMillis());
  }

  /** Nach dem Login: ungesehene Verwarnungen zeigen, Team auf offene Reports hinweisen. */
  public void onJoin(Player p) {
    for (ModerationStore.Punishment w : mod.takeUnseenWarnings(p.getUniqueId(), p.getUsername())) {
      p.sendRichMessage(I18n.tr("moderationservice.text_2", "warnText", warnText(w), "date", date(w.at)));
    }
    if (mc.isStaff(p)) {
      int open = mod.openReports().size();
      if (open > 0) {
        p.sendRichMessage(Msg.info(I18n.tr("moderationservice.offene_anzeigen", "open", open, "value", (open == 1 ? I18n.tr("moderationservice.r_report") : I18n.tr("moderationservice.reports")))));
      }
    }
  }

  private String target(String[] a, String usage) {
    if (a.length < 2 || !McCommand.PLAYER_NAME.matcher(a[1]).matches()) {
      throw new UserException(I18n.tr("moderationservice.benutzung", "usage", usage));
    }
    Optional<Player> online = proxy.getPlayer(a[1]);
    return online.map(Player::getUsername).orElse(mod.displayName(a[1]));
  }

  private void checkAllowed(CommandSource src, String target, String verb) {
    if (src instanceof Player p && p.getUsername().equalsIgnoreCase(target)) {
      throw new UserException(I18n.tr("moderationservice.du_kannst_dich_nicht_selbst", "verb", verb));
    }
    if (mc.isAdminName(target)) {
      throw new UserException(I18n.tr("moderationservice.ist_admin_und_kann_nicht", "target", target, "verb", verb));
    }
    if (mod.isMod(target) && !mc.isAdmin(src)) {
      throw new UserException(I18n.tr("moderationservice.moderatoren_koennen_nur_admins", "verb", verb));
    }
  }

  /** /mc ban|mute|kick|warn <spieler> [dauer] [grund…] */
  public void punish(CommandSource src, String type, String[] a) {
    long now = System.currentTimeMillis();
    String verb = switch (type) {
      case ModerationStore.BAN -> "bannen";
      case ModerationStore.MUTE -> "stummschalten";
      case ModerationStore.KICK -> "kicken";
      default -> "verwarnen";
    };
    boolean timed = type.equals(ModerationStore.BAN) || type.equals(ModerationStore.MUTE);
    String usage = I18n.tr("moderationservice.text_9", "type", type, "value", (timed ? I18n.tr("moderationservice.30m_2h_3d_dauerhaft") : ""), "value2", (type.equals(ModerationStore.WARN) ? I18n.tr("moderationservice.text_8") : I18n.tr("moderationservice.grund_2")));
    String name = target(a, usage);
    checkAllowed(src, name, verb);
    long duration = 0;
    int reasonFrom = 2;
    if (timed && a.length > 2) {
      long d = ModerationStore.parseDuration(a[2]);
      if (d >= 0) {
        duration = d;
        reasonFrom = 3;
      }
    }
    String reason = rest(a, reasonFrom);
    if (reason.length() > 200) {
      throw new UserException(I18n.tr("moderationservice.grund_ist_zu_lang_max_2"));
    }
    if (type.equals(ModerationStore.WARN) && reason.isEmpty()) {
      throw new UserException(I18n.tr("moderationservice.verwarnung_braucht_einen_grund_warn", "name", name));
    }
    Optional<Player> online = proxy.getPlayer(name);
    if (type.equals(ModerationStore.KICK) && online.isEmpty()) {
      throw new UserException(I18n.tr("moderationservice.ist_nicht_online", "name", name));
    }
    String server = online.flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName()).orElse(null);
    ModerationStore.Punishment p = mod.add(type, name, online.map(Player::getUniqueId).orElse(null), reason, who(src),
        now, duration, server);
    String dur = timed ? (p.permanent() ? I18n.tr("common.permanent") : ModerationStore.formatDuration(duration)) : null;
    String reasonText = p.reason == null ? "" : ": " + Msg.esc(p.reason);
    switch (type) {
      case ModerationStore.BAN -> online.ifPresent(pl -> pl.disconnect(mm(banScreen(p, now))));
      case ModerationStore.KICK -> online.ifPresent(pl -> pl.disconnect(mm(kickScreen(p))));
      case ModerationStore.MUTE -> online.ifPresent(pl -> {
        pl.sendRichMessage(Msg.error(I18n.tr("moderationservice.du_wurdest_stummgeschaltet", "dur", dur, "reasonText", reasonText)));
        lobbyRefresh.accept(pl);
      });
      default -> online.ifPresent(pl -> {
        pl.sendRichMessage(warnText(p));
        mod.markNotified(p);
      });
    }
    String done = switch (type) {
      case ModerationStore.BAN -> "gebannt";
      case ModerationStore.MUTE -> "stummgeschaltet";
      case ModerationStore.KICK -> "gekickt";
      default -> "verwarnt";
    };
    String tail = " " + done + (dur == null ? "" : " (" + dur + ")") + reasonText;
    src.sendRichMessage(Msg.ok(I18n.tr("moderationservice.wurde", "name", name, "tail", tail, "value", (online.isEmpty() && !type.equals(ModerationStore.KICK) ? I18n.tr("moderationservice.gerade_offline") : ""))));
    notifyStaff(() -> Msg.info(I18n.tr("moderationservice.wurde_von", "name", name, "who", Msg.esc(who(src)), "tail", tail)), src);
    String icon = switch (type) {
      case ModerationStore.BAN -> "🔨";
      case ModerationStore.MUTE -> "🔇";
      case ModerationStore.KICK -> "👢";
      default -> "⚠️";
    };
    event(I18n.shared(() -> I18n.tr("moderationservice.wurde_von_2", "icon", icon, "md", DiscordBot.md(name), "md2", DiscordBot.md(who(src)), "done", done, "value", (dur == null ? "" : " (" + dur + ")"), "value2", (p.reason == null ? "" : ": " + DiscordBot.md(p.reason)))));
  }

  /** /mc unban|unmute <spieler> */
  public void lift(CommandSource src, String type, String[] a) {
    String name = target(a, "/" + (type.equals(ModerationStore.BAN) ? "unban" : "unmute") + " <spieler>");
    ModerationStore.Punishment p = mod.lift(type, name, who(src), System.currentTimeMillis());
    if (p == null) {
      throw new UserException(I18n.tr("moderationservice.ist_nicht", "name", name, "value", (type.equals(ModerationStore.BAN) ? "gebannt" : "stummgeschaltet")));
    }
    String done = type.equals(ModerationStore.BAN) ? "entbannt" : I18n.tr("moderationservice.nicht_mehr_stummgeschaltet");
    src.sendRichMessage(Msg.ok(I18n.tr("moderationservice.ist", "name", p.name, "done", done)));
    notifyStaff(() -> Msg.info(I18n.tr("moderationservice.ist_von", "name", p.name, "done", done, "who", Msg.esc(who(src)))), src);
    if (type.equals(ModerationStore.MUTE)) {
      proxy.getPlayer(p.name).ifPresent(pl -> {
        pl.sendRichMessage(Msg.ok(I18n.tr("moderationservice.du_darfst_wieder_schreiben")));
        lobbyRefresh.accept(pl);
      });
    }
    event(I18n.shared(() -> I18n.tr("moderationservice.ist_von_2", "value", ((type.equals(ModerationStore.BAN) ? "🔓 **" : "🔊 **") + DiscordBot.md(p.name)), "done", done, "md", DiscordBot.md(who(src)))));
  }

  /** /mc history <spieler> */
  public void history(CommandSource src, String[] a) {
    String name = target(a, I18n.tr("moderationservice.history"));
    long now = System.currentTimeMillis();
    List<ModerationStore.Punishment> h = mod.history(name);
    src.sendRichMessage(Msg.info(I18n.tr("moderationservice.verlauf_von", "name", name, "value", (h.isEmpty() ? I18n.tr("moderationservice.sauber") : I18n.tr("moderationservice.eintraege", "size", h.size())))));
    int n = 0;
    for (ModerationStore.Punishment p : h) {
      if (n++ >= 12) {
        src.sendRichMessage(I18n.tr("moderationservice.aeltere_im_dashboard_moderation"));
        break;
      }
      String status = "";
      if (p.type.equals(ModerationStore.BAN) || p.type.equals(ModerationStore.MUTE)) {
        status = p.isActive(now) ? I18n.tr("moderationservice.aktiv", "remaining", ModerationStore.remaining(p, now))
            : p.liftedAt != 0 ? I18n.tr("moderationservice.aufgehoben_von", "liftedBy", Msg.esc(p.liftedBy)) : I18n.tr("moderationservice.abgelaufen");
      }
      String dur = (p.type.equals(ModerationStore.BAN) || p.type.equals(ModerationStore.MUTE))
          ? " " + (p.permanent() ? I18n.tr("common.permanent") : ModerationStore.formatDuration(p.until - p.at)) : "";
      src.sendRichMessage(I18n.tr("moderationservice.von", "date", date(p.at), "typeLabel", ModerationStore.typeLabel(p.type), "dur", dur, "by", Msg.esc(p.by), "value", (p.reason == null ? "" : ": " + Msg.esc(p.reason)), "status", status));
    }
  }

  // ---------------------------------------------------------------- Reports

  /** /report <spieler> <grund…> – für alle Spieler. */
  public void report(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException(I18n.tr("moderationservice.nur_fuer_spieler"));
    }
    String name = target(a, I18n.tr("moderationservice.report"));
    if (name.equalsIgnoreCase(p.getUsername())) {
      throw new UserException(I18n.tr("moderationservice.du_kannst_dich_nicht_selbst_2"));
    }
    String reason = rest(a, 2);
    if (reason.length() < 3) {
      throw new UserException(I18n.tr("moderationservice.bitte_kurz_sagen_was_los", "name", name));
    }
    if (reason.length() > 200) {
      throw new UserException(I18n.tr("moderationservice.grund_ist_zu_lang_max_2"));
    }
    long now = System.currentTimeMillis();
    if (now - mod.lastReportBy(p.getUsername()) < REPORT_COOLDOWN_MS && !mc.isStaff(p)) {
      throw new UserException(I18n.tr("moderationservice.bitte_warte_kurz_bis_zum"));
    }
    String server = proxy.getPlayer(name).flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName())
        .orElse(p.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse(null));
    ModerationStore.Report r = mod.addReport(p.getUsername(), name, server, reason, now);
    long staffOnline = proxy.getAllPlayers().stream().filter(x -> x != p && mc.isStaff(x)).count();
    p.sendRichMessage(Msg.ok(I18n.tr("moderationservice.danke_dein_report_ist_beim", "id", r.id, "value", (staffOnline == 0 ? I18n.tr("moderationservice.gerade_ist_niemand_online_er") : ""))));
    notifyStaff(() -> Msg.PREFIX + I18n.tr("moderationservice.report_meldet_hin_verlauf_erledigt", "id", r.id, "username", p.getUsername(), "target", r.target, "value", (server == null ? "" : " <gray>(" + server + ")</gray>"), "reason", Msg.esc(reason), "id2", r.id, "target2", r.target, "id3", r.id), p);
    event(I18n.shared(() -> I18n.tr("moderationservice.report_meldet", "id", r.id, "md", DiscordBot.md(p.getUsername()), "md2", DiscordBot.md(r.target), "value", (server == null ? "" : " (" + DiscordBot.md(server) + ")"), "md3", DiscordBot.md(reason))));
  }

  /** /mc reports [all|close <id> [notiz]|tp <id>] */
  public void reports(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "open";
    long now = System.currentTimeMillis();
    switch (op) {
      case "close", "done", "erledigt" -> {
        int id = reportId(a);
        ModerationStore.Report r = mod.closeReport(id, who(src), rest(a, 3), now);
        if (r == null) {
          throw new UserException(I18n.tr("moderationservice.report_gibt_es_nicht_oder", "id", id));
        }
        src.sendRichMessage(Msg.ok(I18n.tr("moderationservice.report_erledigt", "id", id)));
        notifyStaff(() -> Msg.info(I18n.tr("moderationservice.report_wurde_von_erledigt", "id", id, "who", Msg.esc(who(src)))), src);
        proxy.getPlayer(r.reporter).ifPresent(rp -> rp.sendRichMessage(Msg.ok(I18n.tr("moderationservice.dein_report_ueber_wurde_bearbeitet", "id", id, "target", r.target))));
      }
      case "tp", "hin" -> {
        int id = reportId(a);
        ModerationStore.Report r = mod.report(id);
        if (r == null) {
          throw new UserException(I18n.tr("moderationservice.report_gibt_es_nicht", "id", id));
        }
        if (!(src instanceof Player p)) {
          throw new UserException(I18n.tr("moderationservice.nur_im_spiel"));
        }
        Optional<String> where = proxy.getPlayer(r.target).flatMap(Player::getCurrentServer).map(c -> c.getServerInfo().getName());
        String server = where.orElse(r.server);
        if (server == null) {
          throw new UserException(I18n.tr("moderationservice.ist_nicht_online_2", "target", r.target));
        }
        p.sendRichMessage(Msg.info(I18n.tr("moderationservice.zu", "server", server, "value", (where.isEmpty() ? I18n.tr("moderationservice.ist_gerade_offline", "target", r.target) : ""))));
        mc.dispatch(p, new String[] {"join", server});
      }
      default -> {
        boolean all = op.equals("all") || op.equals("alle");
        List<ModerationStore.Report> list = all ? mod.recentReports(10) : mod.openReports();
        src.sendRichMessage(Msg.info((all ? I18n.tr("moderationservice.letzte_reports") : I18n.tr("moderationservice.offene_reports")) + ": " + (list.isEmpty() ? I18n.tr("moderationservice.keine") : list.size())));
        int n = 0;
        for (ModerationStore.Report r : list) {
          if (n++ >= 10) {
            src.sendRichMessage(I18n.tr("moderationservice.weitere_im_dashboard"));
            break;
          }
          src.sendRichMessage(I18n.tr("moderationservice.text_4", "id", r.id, "date", date(r.at), "target", Msg.esc(r.target), "reporter", Msg.esc(r.reporter), "value", (r.server == null ? "" : I18n.tr("moderationservice.auf", "server", r.server)), "reason", Msg.esc(r.reason), "value2", (r.open() ? I18n.tr("moderationservice.hin_erledigt", "id", r.id, "id2", r.id)
                  : I18n.tr("moderationservice.text_3", "closedBy", Msg.esc(r.closedBy)))));
        }
      }
    }
  }

  private static int reportId(String[] a) {
    if (a.length < 3) {
      throw new UserException(I18n.tr("moderationservice.benutzung_mc_reports", "value", a[1]));
    }
    try {
      return Integer.parseInt(a[2].replace("#", ""));
    } catch (NumberFormatException e) {
      throw new UserException(I18n.tr("moderationservice.report_nummer_muss_zahl_sein"));
    }
  }

  // ---------------------------------------------------------------- Moderatoren

  /** /mc team [add|remove|list] <spieler> */
  public void mods(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        if (a.length < 3 || !McCommand.PLAYER_NAME.matcher(a[2]).matches()) {
          throw new UserException(I18n.tr("moderationservice.benutzung_mc_team_add"));
        }
        String n = proxy.getPlayer(a[2]).map(Player::getUsername).orElse(mod.displayName(a[2]));
        src.sendRichMessage(mod.addMod(n) ? Msg.ok(I18n.tr("moderationservice.ist_jetzt_moderator", "n", n)) : Msg.info(I18n.tr("moderationservice.ist_schon_moderator", "n", n)));
        proxy.getPlayer(n).ifPresent(pl -> {
          pl.sendRichMessage(Msg.ok(I18n.tr("moderationservice.du_bist_jetzt_moderator_ban")));
          lobbyRefresh.accept(pl);
        });
      }
      case "remove" -> {
        if (a.length < 3 || !McCommand.PLAYER_NAME.matcher(a[2]).matches()) {
          throw new UserException(I18n.tr("moderationservice.benutzung_mc_team_remove"));
        }
        src.sendRichMessage(mod.removeMod(a[2]) ? Msg.ok(I18n.tr("moderationservice.ist_kein_moderator_mehr", "value", a[2])) : Msg.error(I18n.tr("moderationservice.ist_kein_moderator", "value", a[2])));
        proxy.getPlayer(a[2]).ifPresent(lobbyRefresh);
      }
      default -> {
        List<String> m = mod.mods();
        src.sendRichMessage(Msg.info(I18n.tr("moderationservice.moderatoren", "value", (m.isEmpty() ? "–" : String.join(", ", m)))));
        src.sendRichMessage(Msg.info(I18n.tr("moderationservice.aendern_mc_team_add_remove")));
      }
    }
  }

  /** Neuer Strecken-Rekord im Lobby-Parkour → Discord. */
  public void parkourRecord(String player, String course, long ms) {
    event(I18n.shared(() -> I18n.tr("moderationservice.hat_auf_einen_neuen_parkour", "md", DiscordBot.md(player), "md2", DiscordBot.md(course), "formatTime", formatTime(ms))));
  }

  /** 83456 → "1:23.45". */
  public static String formatTime(long ms) {
    long cs = ms / 10;
    return String.format(Locale.ROOT, "%d:%02d.%02d", cs / 6000, (cs / 100) % 60, cs % 100);
  }

  // ================================================================ Protokoll im Spiel

  /** /mc log [suchbegriff…] – die letzten 12 passenden Einträge. */
  public void auditView(CommandSource src, String[] a) {
    String q = rest(a, 1);
    List<AuditLog.Entry> list = audit.query(q, null, 0, 12);
    src.sendRichMessage(Msg.info(I18n.tr("moderationservice.protokoll_alles_im_dashboard", "value", (q.isEmpty() ? "" : " „" + Msg.esc(q) + "“"), "value2", (list.isEmpty() ? I18n.tr("moderationservice.nichts_gefunden") : I18n.tr("moderationservice.letzten", "size", list.size())))));
    for (int i = list.size() - 1; i >= 0; i--) {
      AuditLog.Entry e = list.get(i);
      src.sendRichMessage(I18n.tr("moderationservice.text_7", "date", date(e.t()), "who", Msg.esc(e.who()), "via", Msg.esc(e.via()), "action", Msg.esc(e.action()), "value", (e.target() == null ? "" : I18n.tr("moderationservice.text_5", "target", Msg.esc(e.target()))), "value2", (e.detail() == null ? "" : I18n.tr("moderationservice.text_6", "detail", Msg.esc(e.detail())))));
    }
  }
}
