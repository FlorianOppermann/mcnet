package de.oppermann.mcnet.social;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Netzwerkweiter Chat: Nachrichten werden zusätzlich an Spieler auf anderen Servern
 * geschickt ("[server] Name: Text"). Der Original-Chat bleibt unangetastet – so gibt es
 * keine Probleme mit signierten Nachrichten. Dazu /msg, /r, /chat und /find.
 */
public final class NetworkChat {

  private final ProxyServer proxy;
  private final NetworkState state;
  /** Spieler, die nur den Chat ihres eigenen Servers sehen wollen. */
  private final Set<UUID> localOnly = ConcurrentHashMap.newKeySet();
  /** Für /r: wem zuletzt geschrieben wurde bzw. wer zuletzt geschrieben hat. */
  private final Map<UUID, UUID> lastPartner = new ConcurrentHashMap<>();

  private volatile DiscordBot discord;
  /** Liefert den Hinweis für stummgeschaltete Spieler, sonst null. */
  private volatile java.util.function.Function<Player, String> muteCheck = p -> null;

  public void setMuteCheck(java.util.function.Function<Player, String> check) {
    this.muteCheck = check;
  }

  /** Name der Lobby – dort blockt das Lobby-Plugin den Chat Stummer selbst (mit eigenem Hinweis). */
  private volatile java.util.function.Supplier<String> lobby = () -> null;

  public void setLobby(java.util.function.Supplier<String> lobby) {
    this.lobby = lobby;
  }

  public NetworkChat(ProxyServer proxy, NetworkState state) {
    this.proxy = proxy;
    this.state = state;
  }

  public void setDiscord(DiscordBot d) {
    this.discord = d;
  }

  public boolean isLocal(UUID id) {
    return localOnly.contains(id);
  }

  public static String serverOf(Player p) {
    return p.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse(null);
  }

  /** Formatiert eine Nachricht von einem anderen Server (Text wird für MiniMessage entschärft). */
  public static String format(String server, String name, String message) {
    return "<dark_gray>[</dark_gray><aqua>" + Msg.esc(server) + "</aqua><dark_gray>]</dark_gray> "
        + "<white>" + Msg.esc(name) + "</white><gray>:</gray> " + Msg.esc(message);
  }

  public void onChat(PlayerChatEvent e) {
    Player sender = e.getPlayer();
    String from = serverOf(sender);
    if (from == null) {
      return;
    }
    String muted = muteCheck.apply(sender);
    if (muted != null) {
      // Signierte Nachrichten kann der Proxy nicht verwerfen (sonst fliegt der Spieler raus) –
      // aber sie gehen nicht ins Netzwerk und nicht nach Discord. Die Lobby blockt sie ganz.
      if (!from.equals(lobby.get())) {
        sender.sendRichMessage(muted);
      }
      return;
    }
    if (state.isChatExcluded(from)) {
      return;
    }
    String line = format(from, sender.getUsername(), e.getMessage());
    DiscordBot d = discord;
    if (d != null) {
      d.chat(from, sender.getUsername(), e.getMessage());
    }
    for (Player p : proxy.getAllPlayers()) {
      if (p == sender || localOnly.contains(p.getUniqueId())) {
        continue;
      }
      String to = serverOf(p);
      if (to == null || to.equals(from) || state.isChatExcluded(to)) {
        continue; // gleicher Server sieht den Original-Chat
      }
      p.sendRichMessage(line);
    }
  }

  void forget(UUID id) {
    localOnly.remove(id);
    lastPartner.remove(id);
  }

  // ---------------------------------------------------------------- Befehle

  private List<String> playerNames(String prefix) {
    String p = prefix.toLowerCase(Locale.ROOT);
    List<String> out = new ArrayList<>();
    for (Player pl : proxy.getAllPlayers()) {
      if (pl.getUsername().toLowerCase(Locale.ROOT).startsWith(p)) {
        out.add(pl.getUsername());
      }
    }
    return out;
  }

  private void whisper(Player from, Player to, String text) {
    String t = Msg.esc(text);
    to.sendRichMessage(I18n.tr("networkchat.dir", "username", from.getUsername(), "t", t));
    from.sendRichMessage(I18n.tr("networkchat.du", "username", to.getUsername(), "t", t));
    lastPartner.put(from.getUniqueId(), to.getUniqueId());
    lastPartner.put(to.getUniqueId(), from.getUniqueId());
  }

  /** /msg <spieler> <text> (Aliase: tell, w, whisper). */
  public SimpleCommand msgCommand() {
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        CommandSource src = inv.source();
        String[] a = inv.arguments();
        if (!(src instanceof Player p)) {
          src.sendRichMessage(I18n.tr("networkchat.nur_fuer_spieler"));
          return;
        }
        if (a.length < 2) {
          p.sendRichMessage(Msg.error(I18n.tr("networkchat.benutzung_msg")));
          return;
        }
        String muted = muteCheck.apply(p);
        if (muted != null) {
          p.sendRichMessage(muted);
          return;
        }
        Optional<Player> to = proxy.getPlayer(a[0]);
        if (to.isEmpty()) {
          p.sendRichMessage(Msg.error(I18n.tr("networkchat.ist_nicht_online", "value", Msg.esc(a[0]))));
          return;
        }
        whisper(p, to.get(), String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length)));
      }

      @Override
      public List<String> suggest(Invocation inv) {
        String[] a = inv.arguments();
        return a.length <= 1 ? playerNames(a.length == 0 ? "" : a[0]) : List.of();
      }
    };
  }

  /** /r <text> – antwortet dem letzten Gesprächspartner. */
  public SimpleCommand replyCommand() {
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        if (!(inv.source() instanceof Player p)) {
          inv.source().sendRichMessage(I18n.tr("networkchat.nur_fuer_spieler"));
          return;
        }
        String[] a = inv.arguments();
        String muted = muteCheck.apply(p);
        if (muted != null) {
          p.sendRichMessage(muted);
          return;
        }
        UUID partner = lastPartner.get(p.getUniqueId());
        Optional<Player> to = partner == null ? Optional.empty()
            : proxy.getAllPlayers().stream().filter(x -> x.getUniqueId().equals(partner)).findFirst();
        if (to.isEmpty()) {
          p.sendRichMessage(Msg.error(I18n.tr("networkchat.niemand_zum_antworten_oder_nicht")));
          return;
        }
        if (a.length == 0) {
          p.sendRichMessage(Msg.error(I18n.tr("networkchat.benutzung_r")));
          return;
        }
        whisper(p, to.get(), String.join(" ", a));
      }
    };
  }

  /** /chat [local|global] – Netzwerk-Chat für sich selbst aus- oder einblenden. */
  public SimpleCommand chatCommand() {
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        if (!(inv.source() instanceof Player p)) {
          inv.source().sendRichMessage(I18n.tr("networkchat.nur_fuer_spieler"));
          return;
        }
        String[] a = inv.arguments();
        boolean local = a.length > 0 ? a[0].equalsIgnoreCase("local")
            : !localOnly.contains(p.getUniqueId());
        if (local) {
          localOnly.add(p.getUniqueId());
          p.sendRichMessage(Msg.info(I18n.tr("networkchat.du_siehst_jetzt_nur_noch")));
        } else {
          localOnly.remove(p.getUniqueId());
          p.sendRichMessage(Msg.info(I18n.tr("networkchat.du_siehst_wieder_den_chat")));
        }
      }

      @Override
      public List<String> suggest(Invocation inv) {
        return List.of("local", "global");
      }
    };
  }

  /** /find <spieler> – auf welchem Server ist jemand? */
  public SimpleCommand findCommand() {
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        CommandSource src = inv.source();
        String[] a = inv.arguments();
        if (a.length != 1) {
          src.sendRichMessage(Msg.error(I18n.tr("networkchat.benutzung_find")));
          return;
        }
        Optional<Player> p = proxy.getPlayer(a[0]);
        String where = p.map(NetworkChat::serverOf).orElse(null);
        if (p.isEmpty()) {
          src.sendRichMessage(Msg.info(I18n.tr("networkchat.ist_nicht_online", "value", Msg.esc(a[0]))));
        } else if (where == null) {
          src.sendRichMessage(Msg.info(I18n.tr("networkchat.verbindet_sich_gerade", "username", p.get().getUsername())));
        } else {
          src.sendRichMessage(Msg.info(I18n.tr("networkchat.ist_auf_hin", "username", p.get().getUsername(), "where", Msg.esc(where), "where2", where)));
        }
      }

      @Override
      public List<String> suggest(Invocation inv) {
        String[] a = inv.arguments();
        return a.length <= 1 ? playerNames(a.length == 0 ? "" : a[0]) : List.of();
      }
    };
  }
}
