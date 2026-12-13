package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.server.UpdateChecker;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Verwaltung bestehender Server: klonen, zurücksetzen, Karte, Plugins und Pakete, Vorgenerierung, Umzug, Updates, Vorlagen, Neustarts, Dauerbetrieb. */
final class ServerAdminCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;

  ServerAdminCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  /** /mc move <server> <knoten> */
  void move(CommandSource src, String[] a) {
    String usage = "/mc move <server> <knoten>   (Knoten: local = Hetzner, siehe /mc nodes)";
    String server = CommandSupport.arg(a, 1, usage);
    String target = CommandSupport.arg(a, 2, usage);
    src.sendRichMessage(Msg.info("Ziehe " + server + " nach " + target + " um – das kann bei großen Welten dauern …"));
    mgr.mover().moveServer(server, target, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(server + " liegt jetzt auf " + target + ".")
            : Msg.error(Msg.describe(err))));
  }

  /** /mc update [server] – ohne Server: neu prüfen und auflisten. */
  void update(CommandSource src, String[] a) {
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
      CommandSupport.send(src, l);
    });
  }

  void template(CommandSource src, String[] a) {
    Templates tp = mgr.templates();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "save" -> {
        String usage = "/mc template save <vorlage> <server> [mitwelt]";
        String tname = CommandSupport.arg(a, 2, usage);
        Templates.checkName(tname);
        ManagedServer s = mgr.get(CommandSupport.arg(a, 3, usage));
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
        String tname = CommandSupport.arg(a, 2, usage);
        Templates.checkName(tname);
        ServerType type = ServerType.parse(CommandSupport.arg(a, 3, usage));
        int i = 4;
        String version = "LATEST";
        if (a.length > 4 && !a[4].contains("=")) {
          version = MinecraftVersions.normalize(a[4]);
          i = 5;
        }
        Map<String, String> opts = CommandSupport.parseOptions(a, i);
        // gleiche Prüfungen wie beim Erstellen (mit Platzhalter-Namen)
        mgr.validate(new ServerManager.CreateRequest("vorlagen-test", type, version,
            opts.getOrDefault("ram", mgr.settings().defaultRam()).toUpperCase(Locale.ROOT), CommandSupport.who(src), opts));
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
        String tname = CommandSupport.arg(a, 2, "/mc template delete <vorlage>");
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
        CommandSupport.send(src, l);
      }
    }
  }

  void cloneCmd(CommandSource src, String[] a) {
    String usage = "/mc clone <quelle> <neuer-name>";
    String from = CommandSupport.arg(a, 1, usage);
    String to = CommandSupport.arg(a, 2, usage);
    CompletableFuture<RegisteredServer> f = mgr.cloneServer(from, to, CommandSupport.who(src),
        m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
    src.sendRichMessage(Msg.ok("Klone " + from + " → " + to + " …"));
    if (src instanceof Player p) {
      mgr.routing().connectWhenReady(p, to, f);
    } else {
      f.whenComplete((rs, err) -> src.sendRichMessage(err == null
          ? Msg.ok(to + " läuft.") : Msg.error(Msg.describe(err))));
    }
  }

  void reset(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc reset <server> confirm");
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

  void mapCmd(CommandSource src, String[] a) {
    String usage = "/mc map <server> <https-link-zur-zip>";
    String name = CommandSupport.arg(a, 1, usage);
    if (a.length < 3) {
      throw new UserException("Benutzung: " + usage);
    }
    mgr.worlds().replaceMap(name, a[2], m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok("Neue Map für " + name + " eingesetzt (alte Welt liegt als "
            + "world.old-…). /mc reset setzt künftig auf diese Map zurück.") : Msg.error(Msg.describe(err))));
  }

  void plugins(CommandSource src, String[] a) {
    String usage = "/mc plugins <server> [list|search <suche>|add <projekt>|remove <datei>]";
    String name = CommandSupport.arg(a, 1, usage);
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
          CommandSupport.send(src, l);
        });
      }
      case "add", "install" -> {
        String slug = CommandSupport.arg(a, 3, "/mc plugins " + name + " add <projekt>");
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
        CommandSupport.send(src, l);
      }
    }
  }

  void restartCmd(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc restart <server> [sekunden]");
    int delay = 10;
    if (a.length > 2) {
      try {
        delay = Integer.parseInt(a[2]);
      } catch (NumberFormatException e) {
        throw new UserException("Sekunden müssen eine Zahl sein.");
      }
    }
    src.sendRichMessage(Msg.info("Neustart von " + name + " in " + delay + " s angekündigt."));
    mgr.schedules().restart(name, delay, "von " + CommandSupport.who(src)).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(name + " ist neu gestartet.") : Msg.error(Msg.describe(err))));
  }

  /** /mc pregen &lt;server&gt; [stop] – Stand der Vorgenerierung bzw. abbrechen. */
  void pregen(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc pregen <server> [stop]");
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

  /** /mc packs · /mc packs &lt;server&gt; [on|off &lt;paket&gt;] · /mc packs create &lt;name&gt; &lt;projekte&gt; · delete &lt;id&gt;. */
  void packs(CommandSource src, String[] a) {
    PluginPacks pk = mgr.packs();
    if (pk == null) {
      throw new UserException("Pakete sind noch nicht bereit.");
    }
    if (a.length < 2) {
      List<String> l = new ArrayList<>();
      l.add("<gold>Pakete</gold> <gray>– an/aus je Server: /mc packs <server></gray>");
      for (PluginPacks.Pack p : pk.all()) {
        String items = p.builtin()
            ? "Plugins: " + CommandSupport.listOr(p.items().get("plugin")) + " · Fabric: " + CommandSupport.listOr(p.items().get("fabric"))
                + " · NeoForge: " + CommandSupport.listOr(p.items().get("neoforge"))
            : String.join(", ", p.items().get("any"));
        l.add(" <aqua>" + p.id() + "</aqua> <white>" + Msg.esc(p.name()) + "</white>" + (p.builtin() ? "" : " <gray>(eigenes)</gray>"));
        l.add("   <gray>" + Msg.esc(items) + "</gray>");
      }
      CommandSupport.send(src, l);
      return;
    }
    String first = a[1].toLowerCase(Locale.ROOT);
    if (first.equals("create") || first.equals("neu")) {
      if (a.length < 4) {
        throw new UserException("Benutzung: /mc packs create <name> <projekt,projekt,…>");
      }
      PluginPacks.Pack p = pk.saveCustom(a[2], "", List.of(CommandSupport.joinFrom(a, 3)), null);
      src.sendRichMessage(Msg.ok("Paket <aqua>" + p.id() + "</aqua> angelegt: " + Msg.esc(String.join(", ", p.items().get("any")))));
      return;
    }
    if (first.equals("delete") || first.equals("löschen")) {
      String id = CommandSupport.arg(a, 2, "/mc packs delete <paket>");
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
    CommandSupport.send(src, l);
  }

  void always(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, "/mc always <server> on|off");
    if (mgr.get(name) == null) {
      throw new UserException("Server gibt es nicht.");
    }
    boolean on = a.length < 3 || a[2].equalsIgnoreCase("on");
    state.setAlwaysOn(name, on);
    src.sendRichMessage(Msg.ok(name + (on ? " bleibt jetzt immer an (kein Schlafmodus, startet automatisch)."
        : " schläft wieder, wenn er leer ist.")));
  }
}
