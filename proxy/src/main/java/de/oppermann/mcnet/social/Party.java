package de.oppermann.mcnet.social;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Partys: Gruppen, die gemeinsam den Server wechseln. Der Leiter wechselt, die anderen folgen.
 * Dazu /invite &lt;spieler&gt;: Einladung (mit Beitreten-Link) auf den eigenen aktuellen Server.
 */
public final class Party {

  static final long INVITE_MS = 120_000;
  static final int MAX_SIZE = 8;

  /** Eine Gruppe; Mitglieder in Beitrittsreihenfolge, der erste ist der Leiter. */
  public static final class Group {
    public final Set<UUID> members = new LinkedHashSet<>();

    public UUID leader() {
      return members.iterator().next();
    }
  }

  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final Map<UUID, Group> byPlayer = new ConcurrentHashMap<>();
  /** Eingeladener → (Einladender, gültig bis). */
  private final Map<UUID, Map.Entry<UUID, Long>> invites = new ConcurrentHashMap<>();

  private volatile java.util.function.Function<Player, String> muteCheck = p -> null;

  public Party(ProxyServer proxy, ServerManager mgr) {
    this.proxy = proxy;
    this.mgr = mgr;
  }

  public void setMuteCheck(java.util.function.Function<Player, String> check) {
    this.muteCheck = check;
  }

  public Group groupOf(UUID player) {
    return byPlayer.get(player);
  }

  private String name(UUID id) {
    return proxy.getPlayer(id).map(Player::getUsername).orElse("?");
  }

  /** Nachricht an alle in der Gruppe – für jeden in seiner Sprache erzeugt. */
  private void tell(Group g, java.util.function.Supplier<String> msg) {
    for (UUID id : List.copyOf(g.members)) {
      proxy.getPlayer(id).ifPresent(p -> Languages.run(p, () -> p.sendRichMessage(msg.get())));
    }
  }

  private static String pre(String s) {
    return I18n.tr("party.party", "s", s);
  }

  // ---------------------------------------------------------------- Befehle

  public void command(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      src.sendRichMessage(Msg.error(I18n.tr("party.nur_fuer_spieler")));
      return;
    }
    String sub = a.length == 0 ? "list" : a[0].toLowerCase(Locale.ROOT);
    try {
      switch (sub) {
        case "invite", "add", "einladen" -> invite(p, arg(a, 1));
        case "accept", "join", "annehmen" -> accept(p, a.length > 1 ? a[1] : null);
        case "deny", "ablehnen" -> {
          invites.remove(p.getUniqueId());
          p.sendRichMessage(pre(I18n.tr("party.einladung_abgelehnt")));
        }
        case "leave", "verlassen" -> leave(p.getUniqueId(), true);
        case "kick" -> kick(p, arg(a, 1));
        case "disband", "auflösen" -> disband(p);
        case "chat", "c" -> chat(p, String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length)));
        case "list", "info" -> list(p);
        default -> help(p);
      }
    } catch (UserException e) {
      p.sendRichMessage(pre(I18n.tr("party.text", "message", Msg.esc(e.getMessage()))));
    }
  }

  private static String arg(String[] a, int i) {
    if (a.length <= i || !McCommand.PLAYER_NAME.matcher(a[i]).matches()) {
      throw new UserException(I18n.tr("party.spielername_fehlt"));
    }
    return a[i];
  }

  private void help(Player p) {
    p.sendRichMessage(pre(I18n.tr("party.party_invite_einladen_party_accept")));
    p.sendRichMessage(pre(I18n.tr("party.wechselt_leiter_den_server_kommt")));
  }

  void invite(Player p, String targetName) {
    Player t = proxy.getPlayer(targetName).orElseThrow(() -> new UserException(I18n.tr("party.ist_nicht_online", "targetName", targetName)));
    if (t.getUniqueId().equals(p.getUniqueId())) {
      throw new UserException(I18n.tr("party.dich_selbst_kannst_du_nicht"));
    }
    Group g = byPlayer.get(p.getUniqueId());
    if (g != null && !g.leader().equals(p.getUniqueId())) {
      throw new UserException(I18n.tr("party.nur_leiter_kann_einladen", "name", name(g.leader())));
    }
    if (g != null && g.members.size() >= MAX_SIZE) {
      throw new UserException(I18n.tr("party.party_ist_voll", "MAX_SIZE", MAX_SIZE));
    }
    if (g != null && g.members.contains(t.getUniqueId())) {
      throw new UserException(I18n.tr("party.ist_schon_in_deiner_party", "username", t.getUsername()));
    }
    invites.put(t.getUniqueId(), Map.entry(p.getUniqueId(), System.currentTimeMillis() + INVITE_MS));
    p.sendRichMessage(pre(I18n.tr("party.einladung_an_verschickt", "username", t.getUsername())));
    t.sendRichMessage(pre(I18n.tr("party.laedt_dich_in_party_annehmen", "username", p.getUsername(), "username2", p.getUsername())));
  }

  void accept(Player p, String fromName) {
    Map.Entry<UUID, Long> inv = invites.get(p.getUniqueId());
    if (inv == null || inv.getValue() < System.currentTimeMillis()) {
      invites.remove(p.getUniqueId());
      throw new UserException(I18n.tr("party.keine_gueltige_einladung"));
    }
    if (fromName != null && !name(inv.getKey()).equalsIgnoreCase(fromName)) {
      throw new UserException(I18n.tr("party.keine_einladung_von", "fromName", fromName));
    }
    invites.remove(p.getUniqueId());
    UUID leader = inv.getKey();
    if (proxy.getPlayer(leader).isEmpty()) {
      throw new UserException(I18n.tr("party.einladende_ist_nicht_mehr_online"));
    }
    leave(p.getUniqueId(), false);
    Group g = byPlayer.computeIfAbsent(leader, k -> {
      Group n = new Group();
      n.members.add(leader);
      return n;
    });
    if (g.members.size() >= MAX_SIZE) {
      throw new UserException(I18n.tr("party.party_ist_voll_2"));
    }
    g.members.add(p.getUniqueId());
    byPlayer.put(p.getUniqueId(), g);
    tell(g, () -> pre(I18n.tr("party.ist_party_beigetreten", "username", p.getUsername())));
    // gleich zum Leiter holen
    proxy.getPlayer(g.leader()).flatMap(Player::getCurrentServer).ifPresent(sc -> follow(p, sc));
  }

  /** Spieler verlässt die Party (auch beim Ausloggen). */
  public void leave(UUID id, boolean announce) {
    Group g = byPlayer.remove(id);
    if (g == null) {
      if (announce) {
        proxy.getPlayer(id).ifPresent(p -> p.sendRichMessage(pre(I18n.tr("party.du_bist_in_keiner_party"))));
      }
      return;
    }
    boolean wasLeader = g.leader().equals(id);
    g.members.remove(id);
    String n = name(id);
    if (announce) {
      proxy.getPlayer(id).ifPresent(p -> p.sendRichMessage(pre(I18n.tr("party.du_hast_party_verlassen"))));
    }
    if (g.members.size() <= 1) {
      for (UUID rest : List.copyOf(g.members)) {
        byPlayer.remove(rest);
        proxy.getPlayer(rest).ifPresent(p -> p.sendRichMessage(pre(I18n.tr("party.party_wurde_aufgeloest"))));
      }
      g.members.clear();
      return;
    }
    tell(g, () -> pre(I18n.tr("party.hat_party_verlassen", "n", n, "value", (wasLeader ? I18n.tr("party.neuer_leiter", "name", name(g.leader())) : ""))));
  }

  private void kick(Player p, String targetName) {
    Group g = requireLeader(p);
    UUID t = g.members.stream().filter(id -> name(id).equalsIgnoreCase(targetName)).findFirst()
        .orElseThrow(() -> new UserException(I18n.tr("party.ist_nicht_in_deiner_party", "targetName", targetName)));
    proxy.getPlayer(t).ifPresent(x -> x.sendRichMessage(pre(I18n.tr("party.du_wurdest_aus_party_entfernt"))));
    leave(t, false);
  }

  private void disband(Player p) {
    Group g = requireLeader(p);
    tell(g, () -> pre(I18n.tr("party.party_wurde_aufgeloest")));
    for (UUID id : List.copyOf(g.members)) {
      byPlayer.remove(id);
    }
    g.members.clear();
  }

  private Group requireLeader(Player p) {
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null) {
      throw new UserException(I18n.tr("party.du_bist_in_keiner_party_2"));
    }
    if (!g.leader().equals(p.getUniqueId())) {
      throw new UserException(I18n.tr("party.darf_nur_leiter", "name", name(g.leader())));
    }
    return g;
  }

  public void chat(Player p, String text) {
    if (muteCheck.apply(p) != null) {
      throw new UserException(I18n.tr("party.du_bist_stummgeschaltet"));
    }
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null) {
      throw new UserException(I18n.tr("party.du_bist_in_keiner_party_3"));
    }
    if (text.isBlank()) {
      throw new UserException(I18n.tr("party.pc"));
    }
    tell(g, () -> I18n.tr("party.party_2", "username", Msg.esc(p.getUsername()), "text", Msg.esc(text)));
  }

  private void list(Player p) {
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null) {
      help(p);
      return;
    }
    List<String> names = new ArrayList<>();
    for (UUID id : g.members) {
      String where = proxy.getPlayer(id).flatMap(Player::getCurrentServer)
          .map(sc -> sc.getServerInfo().getName()).orElse("?");
      names.add((id.equals(g.leader()) ? "<gold>★</gold> " : "") + "<white>" + Msg.esc(name(id)) + "</white> <gray>("
          + where + ")</gray>");
    }
    p.sendRichMessage(pre(String.join(", ", names)));
  }

  // ---------------------------------------------------------------- Mitziehen

  /** Leiter hat den Server gewechselt → Mitglieder folgen. */
  public void onServerConnected(Player p, String server) {
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null || !g.leader().equals(p.getUniqueId())) {
      return;
    }
    for (UUID id : List.copyOf(g.members)) {
      if (id.equals(p.getUniqueId())) {
        continue;
      }
      proxy.getPlayer(id).ifPresent(m -> {
        String cur = m.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse("");
        if (cur.equals(server)) {
          return;
        }
        if (!mgr.routing().mayJoin(m, server)) {
          m.sendRichMessage(pre(I18n.tr("party.ist_auf_dort_hast_du", "username", p.getUsername(), "server", server)));
          return;
        }
        m.sendRichMessage(pre(I18n.tr("party.du_folgst_nach", "username", p.getUsername(), "server", server)));
        proxy.getServer(server).ifPresent(rs -> m.createConnectionRequest(rs).fireAndForget());
      });
    }
  }

  private void follow(Player p, ServerConnection leaderConn) {
    String server = leaderConn.getServerInfo().getName();
    String cur = p.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse("");
    if (!cur.equals(server) && mgr.routing().mayJoin(p, server)) {
      proxy.getServer(server).ifPresent(rs -> p.createConnectionRequest(rs).fireAndForget());
    }
  }

  // ---------------------------------------------------------------- /invite

  /** /invite <spieler>: auf den eigenen aktuellen Server einladen (bei eigenem Privat-Server mit Zugang). */
  public void serverInvite(Player p, String targetName, McCommand mc, NetworkState state) {
    String server = p.getCurrentServer().map(c -> c.getServerInfo().getName())
        .orElseThrow(() -> new UserException(I18n.tr("party.du_bist_auf_keinem_server")));
    if (mgr.get(server) == null) {
      throw new UserException(I18n.tr("party.in_lobby_muss_niemand_eingeladen"));
    }
    boolean granted = false;
    if (state.isPrivate(server) && (mc.isAdmin(p) || mc.isOwner(p.getUsername(), server))) {
      granted = state.addMember(server, targetName);
    } else if (state.isPrivate(server) && !state.isMember(server, targetName)) {
      throw new UserException(I18n.tr("party.ist_privat_nur_besitzer_kann", "server", server));
    }
    Optional<Player> t = proxy.getPlayer(targetName);
    if (t.isEmpty()) {
      p.sendRichMessage(Msg.ok(granted ? I18n.tr("party.darf_jetzt_auf_ist_gerade", "targetName", targetName, "server", server)
          : I18n.tr("party.ist_nicht_online", "targetName", targetName)));
      return;
    }
    t.get().sendRichMessage(Msg.info(I18n.tr("party.laedt_dich_auf_beitreten", "username", Msg.esc(p.getUsername()), "server", server, "server2", server)));
    p.sendRichMessage(Msg.ok(I18n.tr("party.einladung_an_verschickt_2", "username", Msg.esc(t.get().getUsername()), "value", (granted ? I18n.tr("party.zugang_erteilt") : "."))));
  }

  // ---------------------------------------------------------------- Velocity-Befehle

  public static SimpleCommand partyCommand(Party party) {
    return inv -> party.command(inv.source(), inv.arguments());
  }

  public static SimpleCommand partyChat(Party party) {
    return inv -> {
      if (inv.source() instanceof Player p) {
        try {
          party.chat(p, String.join(" ", inv.arguments()));
        } catch (UserException e) {
          p.sendRichMessage(pre(I18n.tr("party.text", "message", Msg.esc(e.getMessage()))));
        }
      }
    };
  }

  public static SimpleCommand inviteCommand(Party party, McCommand mc, NetworkState state) {
    return inv -> {
      if (!(inv.source() instanceof Player p)) {
        return;
      }
      try {
        if (inv.arguments().length < 1 || !McCommand.PLAYER_NAME.matcher(inv.arguments()[0]).matches()) {
          throw new UserException(I18n.tr("party.invite_laedt_auf_deinen_aktuellen"));
        }
        party.serverInvite(p, inv.arguments()[0], mc, state);
      } catch (UserException e) {
        p.sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
      }
    };
  }
}
