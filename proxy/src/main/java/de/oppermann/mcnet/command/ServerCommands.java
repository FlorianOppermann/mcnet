package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.HealthWatch;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Server finden, beitreten, anlegen, starten, stoppen, löschen; Logs; eigene Server von Spielern (Zugang,
 * Freischaltung).
 */
final class ServerCommands {

  private final McCommand mc;
  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;

  ServerCommands(McCommand mc) {
    this.mc = mc;
    this.proxy = mc.proxy;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  void types(CommandSource src) {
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
    CommandSupport.send(src, l);
  }

  void list(CommandSource src) {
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
    CommandSupport.send(src, l);
  }

  void info(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc info <name>");
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server '" + name + "' gibt es nicht.");
    }
    String status = mgr.isPending(s.name) ? "startet" : mgr.isBusy(s.name) ? "beschäftigt"
        : s.running ? "läuft" : "schläft";
    int players = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
    String created = s.createdAt > 0
        ? new SimpleDateFormat("dd.MM.yyyy HH:mm").format(new Date(s.createdAt)) : "?";
    CommandSupport.send(src, java.util.Arrays.asList(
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

  void lobby(CommandSource src) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
    if (lobby.isEmpty()) {
      throw new UserException("Lobby-Server '" + mgr.settings().lobbyServer() + "' ist nicht konfiguriert.");
    }
    p.createConnectionRequest(lobby.get()).fireAndForget();
  }

  void join(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    String name = CommandSupport.arg(a, 1, "/mc join <name>");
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
    mgr.routing().connectWhenReady(p, s.name, mgr.lifecycle().ensureRunning(s.name));
  }

  void create(CommandSource src, String[] a) {
    String usage = "/mc create <name> <typ> [version] [key=value …]  oder  /mc create <name> template=<vorlage>";
    String name = CommandSupport.arg(a, 1, usage);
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
    Map<String, String> opts = CommandSupport.parseOptions(a, i);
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
    boolean playerServer = !mc.isAdmin(src);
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
        new ServerManager.CreateRequest(name, type, version, ram, CommandSupport.who(src), opts);
    CompletableFuture<RegisteredServer> f =
        mgr.creator().create(req, m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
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

  /** /mc access <server> [open|private|add <spieler>|remove <spieler>] */
  void access(CommandSource src, String[] a) {
    String usage = "/mc access <server> [open|private|add <spieler>|remove <spieler>]";
    String server = CommandSupport.arg(a, 1, usage);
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
        String player = CommandSupport.playerArg(a, 3, usage);
        state.addMember(server, player);
        src.sendRichMessage(Msg.ok(Msg.esc(player) + " darf jetzt auf " + server
            + (state.whitelistOn() ? " (und ins Netzwerk, auch ohne Whitelist)." : ".")));
        proxy.getPlayer(player).ifPresent(t -> t.sendRichMessage(Msg.info(Msg.esc(CommandSupport.who(src))
            + " hat dich auf <aqua>" + server + "</aqua> eingeladen. <click:run_command:'/mc join " + server
            + "'><green>[Beitreten]</green></click>")));
      }
      case "remove", "kick" -> {
        String player = CommandSupport.playerArg(a, 3, usage);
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
  void creators(CommandSource src, String[] a) {
    String usage = "/mc creators [add|remove <spieler>|limit <anzahl> <ram>]";
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "add" -> {
        String p = CommandSupport.playerArg(a, 2, usage);
        state.addCreator(p);
        src.sendRichMessage(Msg.ok(Msg.esc(p) + " darf jetzt eigene Server erstellen ("
            + state.playerServers() + " × max. " + Settings.formatRam(state.playerRamMb()) + ")."));
      }
      case "remove" -> {
        String p = CommandSupport.playerArg(a, 2, usage);
        src.sendRichMessage(state.removeCreator(p) ? Msg.ok(Msg.esc(p) + " darf keine Server mehr erstellen "
            + "(bestehende bleiben).") : Msg.error(Msg.esc(p) + " war nicht freigeschaltet."));
      }
      case "limit" -> {
        int n;
        try {
          n = Integer.parseInt(CommandSupport.arg(a, 2, usage));
        } catch (NumberFormatException e) {
          throw new UserException("Anzahl als Zahl, z. B. /mc creators limit 1 3G");
        }
        int ram = MinecraftVersions.parseRamMb(CommandSupport.arg(a, 3, usage).toUpperCase(Locale.ROOT));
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

  /** Modpacks brauchen mehr RAM: 6G, aber höchstens maxram und mindestens defaultram. */
  private String modpackDefaultRam() {
    Settings c = mgr.settings();
    int mb = Math.max(MinecraftVersions.parseRamMb(c.defaultRam()), Math.min(6144, c.maxRamMb()));
    return Settings.formatRam(mb);
  }

  void start(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc start <name>");
    src.sendRichMessage(Msg.info("Starte " + Msg.esc(name) + " …"));
    mgr.lifecycle().ensureRunning(name).whenComplete((rs, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " läuft. <click:run_command:'/mc join " + name
            + "'><green>[Beitreten]</green></click>")
        : Msg.error(Msg.describe(err))));
  }

  void stop(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc stop <name>");
    src.sendRichMessage(Msg.info("Stoppe " + Msg.esc(name) + " …"));
    mgr.lifecycle().stop(name, "von " + CommandSupport.who(src)).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " gestoppt. Die Welt bleibt erhalten.") : Msg.error(Msg.describe(err))));
  }

  void delete(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc delete <name> confirm");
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
    mgr.lifecycle().delete(name).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " gelöscht.") : Msg.error(Msg.describe(err))));
  }

  void logs(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc logs <name> [zeilen]");
    int lines = 15;
    if (a.length > 2) {
      try {
        lines = Math.max(1, Math.min(60, Integer.parseInt(a[2])));
      } catch (NumberFormatException e) {
        throw new UserException("Zeilenzahl muss eine Zahl sein.");
      }
    }
    mgr.lifecycle().logs(name, lines).whenComplete((text, err) -> {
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
      CommandSupport.send(src, l);
    });
  }

  void op(CommandSource src, String[] a) {
    String usage = "/mc op <server> <spieler>";
    String server = CommandSupport.arg(a, 1, usage);
    String player = CommandSupport.playerArg(a, 2, usage);
    if (server.equals(mgr.settings().lobbyServer())) {
      throw new UserException("OP in der Lobby vergibst du im Admin-Menü (Spieler & Rechte).");
    }
    mgr.lifecycle().op(server, player).whenComplete((res, err) -> src.sendRichMessage(err == null
        ? Msg.ok(server + ": " + Msg.esc(res)) : Msg.error(Msg.describe(err))));
  }

  void wizard(CommandSource src, String[] a) {
    if (!(src instanceof Player p)) {
      throw new UserException("Nur für Spieler.");
    }
    java.util.UUID id = p.getUniqueId();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "show";
    CreateWizard.Draft d = mc.drafts.computeIfAbsent(id, k -> new CreateWizard.Draft(mgr.settings().defaultRam()));
    switch (op) {
      case "show" -> { }
      case "cancel" -> {
        mc.drafts.remove(id);
        p.sendRichMessage(Msg.info("Abgebrochen."));
        return;
      }
      case "create" -> {
        if (d.name.isEmpty()) {
          throw new UserException("Bitte zuerst einen Namen setzen.");
        }
        mc.drafts.remove(id);
        String[] args = d.toCreateArgs();
        create(p, args);
        String[] e = McCommand.auditEntry("create", args);
        mc.audit(p, e[0], e[1], e[2]);
        return;
      }
      default -> {
        String value = a.length > 2 ? a[2] : "";
        d.set(op, value);
      }
    }
    CommandSupport.send(p, CreateWizard.render(d, mgr.settings()));
  }
}
