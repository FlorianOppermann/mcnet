package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.config.SetupAssistant;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebAccounts;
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

/** Netzwerkweite Einstellungen: Whitelist, Admins, Live-Einstellungen, MOTD, Discord, Chat, Knoten, Dashboard-Zugang, Einrichtung, Discord-Verknüpfung. */
final class NetworkCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;
  private final Settings baseSettings;

  NetworkCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
    this.baseSettings = mc.baseSettings;
  }

  /** /mc setup – Einrichtungs-Assistent: in der Lobby als Menü, sonst Stand + Wege dorthin. */
  void setupCmd(CommandSource src, String[] a) {
    SetupAssistant s = mc.setup;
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
        .filter(n -> n.equals(mgr.settings().lobbyServer())).isPresent() && mc.lobbyBridge != null) {
      mc.lobbyBridge.pushEvent(p, "setup");
      return;
    }
    List<String> l = new ArrayList<>();
    l.add("<gold><b>Einrichtung</b></gold> <gray>" + s.doneCount() + " von " + SetupAssistant.STEPS.size() + " erledigt");
    for (SetupAssistant.Step st : SetupAssistant.STEPS) {
      l.add((s.done(st.id()) ? " <green>✔</green> " : " <gray>○</gray> ") + "<white>" + st.label() + "</white> <dark_gray>– "
          + Msg.esc(st.hint()));
    }
    l.add("<gray>Weiter in der Lobby (<white>/lobby</white>, dann <white>/mc setup</white>)"
        + (mc.webUrl == null || mc.webUrl.isBlank() ? "" : " oder im Dashboard: <aqua><click:open_url:'" + mc.webUrl + "/#/setup'>"
            + Msg.esc(mc.webUrl) + "/#/setup</click></aqua>"));
    CommandSupport.send(src, l);
  }

  /** /mc web – Registrierungscode fürs Dashboard; /mc web remove <name> – Konto löschen. */
  void web(CommandSource src, String[] a) {
    WebAccounts acc = mc.webAccounts;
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
      String name = CommandSupport.arg(a, 2, "/mc web remove <spieler>");
      src.sendRichMessage(acc.remove(name) ? Msg.ok("Dashboard-Konto von " + Msg.esc(name) + " gelöscht.")
          : Msg.error("Kein Konto für " + Msg.esc(name) + "."));
      return;
    }
    if (!(src instanceof Player p)) {
      throw new UserException("Den Code bekommst du nur im Spiel (er gehört zu deinem Minecraft-Konto).");
    }
    String code = acc.createCode(p.getUsername());
    String url = mc.webUrl;
    p.sendRichMessage(Msg.ok("Dein Dashboard-Code: <white><b>" + code + "</b></white> <gray>(10 min gültig)</gray>"));
    p.sendRichMessage(Msg.info("Öffne " + (url == null || url.isBlank()
        ? "das Dashboard (über Tailscale, siehe README)"
        : "<click:open_url:'" + url + "'><aqua><u>" + Msg.esc(url) + "</u></aqua></click>")
        + ", wähle <white>Konto erstellen</white>, gib den Code und ein Passwort ein. "
        + "<gray>Passwort vergessen? Einfach erneut /mc web.</gray>"));
  }

  /** /mc nodes [reload] – Knoten (Hetzner + Homelab) mit Status. */
  void nodes(CommandSource src, String[] a) {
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
    CommandSupport.send(src, l);
  }

  void link(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    DiscordBot d = mc.discordRef;
    if (d == null || !d.isEnabled()) {
      throw new UserException("Discord ist nicht eingerichtet.");
    }
    String code = d.createLinkCode(p.getUsername());
    p.sendRichMessage(Msg.ok("Schreib in den Discord-Kanal: <white><b>!link " + code + "</b></white> "
        + "<gray>(10 min gültig)</gray>"));
  }

  void whitelist(CommandSource src, String[] a) {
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
        String n = CommandSupport.playerArg(a, 2, "/mc whitelist add <spieler>");
        src.sendRichMessage(state.whitelistAdd(n)
            ? Msg.ok(n + " steht jetzt auf der Whitelist.") : Msg.info(n + " steht schon drauf."));
      }
      case "remove" -> {
        String n = CommandSupport.playerArg(a, 2, "/mc whitelist remove <spieler>");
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

  void admins(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String n = CommandSupport.playerArg(a, 2, "/mc admins add <spieler>");
        src.sendRichMessage(state.addAdmin(n)
            ? Msg.ok(n + " ist jetzt Admin.") : Msg.info(n + " ist schon Admin."));
      }
      case "remove" -> {
        String n = CommandSupport.playerArg(a, 2, "/mc admins remove <spieler>");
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

  void showSettings(CommandSource src) {
    Settings c = mgr.settings();
    CommandSupport.send(src, List.of(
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
    String key = CommandSupport.arg(a, 1, usage);
    String val = CommandSupport.arg(a, 2, usage);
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

  void motd(CommandSource src, String[] a) {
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

  void discord(CommandSource src, String[] a) {
    DiscordBot d = mc.discordRef;
    if (d == null) {
      throw new UserException("Discord ist nicht initialisiert.");
    }
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "reload" -> src.sendRichMessage(Msg.info(Msg.esc(d.reload())));
      case "test" -> {
        d.event("👋 Testnachricht von mcnet (" + DiscordBot.md(CommandSupport.who(src)) + ")", null);
        src.sendRichMessage(Msg.info("Testnachricht geschickt. Status: " + Msg.esc(d.statusText())));
      }
      default -> src.sendRichMessage(Msg.info("Discord: " + Msg.esc(d.statusText())
          + " · Befehle: /mc discord reload|test"));
    }
  }

  void chat(CommandSource src, String[] a) {
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    if (op.equals("on") || op.equals("off")) {
      String server = CommandSupport.arg(a, 2, "/mc chat on|off <server>");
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
}
