package de.oppermann.mcnet.social;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import de.oppermann.mcnet.command.McCommand;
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

  public Party(ProxyServer proxy, ServerManager mgr) {
    this.proxy = proxy;
    this.mgr = mgr;
  }

  private volatile java.util.function.Function<Player, String> muteCheck = p -> null;

  public void setMuteCheck(java.util.function.Function<Player, String> check) {
    this.muteCheck = check;
  }

  public Group groupOf(UUID player) {
    return byPlayer.get(player);
  }

  private String name(UUID id) {
    return proxy.getPlayer(id).map(Player::getUsername).orElse("?");
  }

  private void tell(Group g, String msg) {
    for (UUID id : List.copyOf(g.members)) {
      proxy.getPlayer(id).ifPresent(p -> p.sendRichMessage(msg));
    }
  }

  private static String pre(String s) {
    return "<dark_gray>[<light_purple>Party</light_purple>]</dark_gray> " + s;
  }

  // ---------------------------------------------------------------- Befehle

  public void command(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      src.sendRichMessage(Msg.error("Nur für Spieler."));
      return;
    }
    String sub = a.length == 0 ? "list" : a[0].toLowerCase(Locale.ROOT);
    try {
      switch (sub) {
        case "invite", "add", "einladen" -> invite(p, arg(a, 1));
        case "accept", "join", "annehmen" -> accept(p, a.length > 1 ? a[1] : null);
        case "deny", "ablehnen" -> {
          invites.remove(p.getUniqueId());
          p.sendRichMessage(pre("<gray>Einladung abgelehnt."));
        }
        case "leave", "verlassen" -> leave(p.getUniqueId(), true);
        case "kick" -> kick(p, arg(a, 1));
        case "disband", "auflösen" -> disband(p);
        case "chat", "c" -> chat(p, String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length)));
        case "list", "info" -> list(p);
        default -> help(p);
      }
    } catch (UserException e) {
      p.sendRichMessage(pre("<red>" + Msg.esc(e.getMessage())));
    }
  }

  private static String arg(String[] a, int i) {
    if (a.length <= i || !McCommand.PLAYER_NAME.matcher(a[i]).matches()) {
      throw new UserException("Spielername fehlt.");
    }
    return a[i];
  }

  private void help(Player p) {
    p.sendRichMessage(pre("<white>/party invite \\<spieler></white> <gray>einladen</gray> · "
        + "<white>/party accept</white> · <white>/party leave</white> · <white>/party kick \\<spieler></white> · "
        + "<white>/party list</white> · <white>/pc \\<text></white> <gray>Party-Chat</gray>"));
    p.sendRichMessage(pre("<gray>Wechselt der Leiter den Server, kommt die Party automatisch mit.</gray>"));
  }

  void invite(Player p, String targetName) {
    Player t = proxy.getPlayer(targetName).orElseThrow(() -> new UserException(targetName + " ist nicht online."));
    if (t.getUniqueId().equals(p.getUniqueId())) {
      throw new UserException("Dich selbst kannst du nicht einladen.");
    }
    Group g = byPlayer.get(p.getUniqueId());
    if (g != null && !g.leader().equals(p.getUniqueId())) {
      throw new UserException("Nur der Leiter (" + name(g.leader()) + ") kann einladen.");
    }
    if (g != null && g.members.size() >= MAX_SIZE) {
      throw new UserException("Die Party ist voll (" + MAX_SIZE + ").");
    }
    if (g != null && g.members.contains(t.getUniqueId())) {
      throw new UserException(t.getUsername() + " ist schon in deiner Party.");
    }
    invites.put(t.getUniqueId(), Map.entry(p.getUniqueId(), System.currentTimeMillis() + INVITE_MS));
    p.sendRichMessage(pre("Einladung an <white>" + t.getUsername() + "</white> verschickt."));
    t.sendRichMessage(pre("<white>" + p.getUsername() + "</white> lädt dich in die Party ein. "
        + "<click:run_command:'/party accept " + p.getUsername() + "'><green>[Annehmen]</green></click> "
        + "<click:run_command:'/party deny'><red>[Ablehnen]</red></click> <gray>(2 min)"));
  }

  void accept(Player p, String fromName) {
    Map.Entry<UUID, Long> inv = invites.get(p.getUniqueId());
    if (inv == null || inv.getValue() < System.currentTimeMillis()) {
      invites.remove(p.getUniqueId());
      throw new UserException("Keine gültige Einladung.");
    }
    if (fromName != null && !name(inv.getKey()).equalsIgnoreCase(fromName)) {
      throw new UserException("Keine Einladung von " + fromName + ".");
    }
    invites.remove(p.getUniqueId());
    UUID leader = inv.getKey();
    if (proxy.getPlayer(leader).isEmpty()) {
      throw new UserException("Der Einladende ist nicht mehr online.");
    }
    leave(p.getUniqueId(), false);
    Group g = byPlayer.computeIfAbsent(leader, k -> {
      Group n = new Group();
      n.members.add(leader);
      return n;
    });
    if (g.members.size() >= MAX_SIZE) {
      throw new UserException("Die Party ist voll.");
    }
    g.members.add(p.getUniqueId());
    byPlayer.put(p.getUniqueId(), g);
    tell(g, pre("<white>" + p.getUsername() + "</white> ist der Party beigetreten."));
    // gleich zum Leiter holen
    proxy.getPlayer(g.leader()).flatMap(Player::getCurrentServer).ifPresent(sc -> follow(p, sc));
  }

  /** Spieler verlässt die Party (auch beim Ausloggen). */
  public void leave(UUID id, boolean announce) {
    Group g = byPlayer.remove(id);
    if (g == null) {
      if (announce) {
        proxy.getPlayer(id).ifPresent(p -> p.sendRichMessage(pre("<gray>Du bist in keiner Party.")));
      }
      return;
    }
    boolean wasLeader = g.leader().equals(id);
    g.members.remove(id);
    String n = name(id);
    if (announce) {
      proxy.getPlayer(id).ifPresent(p -> p.sendRichMessage(pre("Du hast die Party verlassen.")));
    }
    if (g.members.size() <= 1) {
      for (UUID rest : List.copyOf(g.members)) {
        byPlayer.remove(rest);
        proxy.getPlayer(rest).ifPresent(p -> p.sendRichMessage(pre("<gray>Die Party wurde aufgelöst.")));
      }
      g.members.clear();
      return;
    }
    tell(g, pre("<white>" + n + "</white> hat die Party verlassen."
        + (wasLeader ? " Neuer Leiter: <white>" + name(g.leader()) + "</white>" : "")));
  }

  private void kick(Player p, String targetName) {
    Group g = requireLeader(p);
    UUID t = g.members.stream().filter(id -> name(id).equalsIgnoreCase(targetName)).findFirst()
        .orElseThrow(() -> new UserException(targetName + " ist nicht in deiner Party."));
    proxy.getPlayer(t).ifPresent(x -> x.sendRichMessage(pre("<red>Du wurdest aus der Party entfernt.")));
    leave(t, false);
  }

  private void disband(Player p) {
    Group g = requireLeader(p);
    tell(g, pre("<gray>Die Party wurde aufgelöst."));
    for (UUID id : List.copyOf(g.members)) {
      byPlayer.remove(id);
    }
    g.members.clear();
  }

  private Group requireLeader(Player p) {
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null) {
      throw new UserException("Du bist in keiner Party.");
    }
    if (!g.leader().equals(p.getUniqueId())) {
      throw new UserException("Das darf nur der Leiter (" + name(g.leader()) + ").");
    }
    return g;
  }

  public void chat(Player p, String text) {
    if (muteCheck.apply(p) != null) {
      throw new UserException("Du bist stummgeschaltet.");
    }
    Group g = byPlayer.get(p.getUniqueId());
    if (g == null) {
      throw new UserException("Du bist in keiner Party. /party invite <spieler>");
    }
    if (text.isBlank()) {
      throw new UserException("/pc <text>");
    }
    tell(g, "<light_purple>[Party] <white>" + Msg.esc(p.getUsername()) + "</white>: <gray>" + Msg.esc(text));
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
          m.sendRichMessage(pre("<yellow>" + p.getUsername() + " ist auf " + server
              + " – dort hast du keinen Zugang."));
          return;
        }
        m.sendRichMessage(pre("Du folgst <white>" + p.getUsername() + "</white> nach <aqua>" + server + "</aqua> …"));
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
        .orElseThrow(() -> new UserException("Du bist auf keinem Server."));
    if (mgr.get(server) == null) {
      throw new UserException("In die Lobby muss niemand eingeladen werden – geh auf einen Server und versuch es dort.");
    }
    boolean granted = false;
    if (state.isPrivate(server) && (mc.isAdmin(p) || mc.isOwner(p.getUsername(), server))) {
      granted = state.addMember(server, targetName);
    } else if (state.isPrivate(server) && !state.isMember(server, targetName)) {
      throw new UserException(server + " ist privat – nur der Besitzer kann einladen.");
    }
    Optional<Player> t = proxy.getPlayer(targetName);
    if (t.isEmpty()) {
      p.sendRichMessage(Msg.ok(granted ? targetName + " darf jetzt auf " + server + " (ist gerade offline)."
          : targetName + " ist nicht online."));
      return;
    }
    t.get().sendRichMessage(Msg.info("<white>" + Msg.esc(p.getUsername()) + "</white> lädt dich auf <aqua>"
        + server + "</aqua> ein. <click:run_command:'/mc join " + server + "'><green>[Beitreten]</green></click>"));
    p.sendRichMessage(Msg.ok("Einladung an " + Msg.esc(t.get().getUsername()) + " verschickt"
        + (granted ? " (Zugang erteilt)." : ".")));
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
          p.sendRichMessage(pre("<red>" + Msg.esc(e.getMessage())));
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
          throw new UserException("/invite <spieler> – lädt auf deinen aktuellen Server ein");
        }
        party.serverInvite(p, inv.arguments()[0], mc, state);
      } catch (UserException e) {
        p.sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
      }
    };
  }
}
