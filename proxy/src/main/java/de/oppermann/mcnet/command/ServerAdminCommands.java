package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.I18n;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Verwaltung bestehender Server: klonen, zurücksetzen, Karte, Plugins und Pakete, Vorgenerierung, Umzug, Updates,
 * Vorlagen, Neustarts, Dauerbetrieb.
 */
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
    String usage = I18n.tr("serveradmincommands.mc_move_knoten_local_hetzner");
    String server = CommandSupport.arg(a, 1, usage);
    String target = CommandSupport.arg(a, 2, usage);
    src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.ziehe_nach_um_kann_bei", "server", server, "target", target)));
    mgr.mover().moveServer(server, target, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(I18n.tr("serveradmincommands.liegt_jetzt_auf", "server", server, "target", target))
            : Msg.error(Msg.describe(err))));
  }

  /** /mc update [server] – ohne Server: neu prüfen und auflisten. */
  void update(CommandSource src, String[] a) {
    if (a.length > 1) {
      String server = a[1].toLowerCase(Locale.ROOT);
      UpdateChecker.Update u = mgr.updater().updateFor(server);
      if (u == null) {
        throw new UserException(I18n.tr("serveradmincommands.fuer_ist_kein_update_bekannt", "server", server));
      }
      if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
        src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.jetzt_aktualisieren", "server", server, "from", Msg.esc(u.from()), "to", Msg.esc(u.to()), "value", (u.kind().equals("version")
                ? I18n.tr("serveradmincommands.welt_wird_dabei_auf_neue") : ""), "server2", server)));
        return;
      }
      mgr.updater().applyUpdate(server, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
          src.sendRichMessage(err == null ? Msg.ok(I18n.tr("serveradmincommands.ist_aktualisiert", "server", server)) : Msg.error(Msg.describe(err))));
      return;
    }
    src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.pruefe_auf_updates")));
    java.util.concurrent.CompletableFuture.runAsync(mgr.updater()::checkUpdates).whenComplete((v, err) -> {
      List<String> l = new ArrayList<>();
      l.add(I18n.tr("serveradmincommands.updates"));
      for (ManagedServer s : mgr.all()) {
        UpdateChecker.Update u = mgr.updater().updateFor(s.name);
        if (u != null) {
          l.add(I18n.tr("serveradmincommands.aktualisieren", "name", s.name, "from", Msg.esc(u.from()), "to", Msg.esc(u.to()), "name2", s.name));
        }
      }
      if (l.size() == 1) {
        l.add(I18n.tr("serveradmincommands.alles_aktuell_server_mit_version"));
      }
      CommandSupport.send(src, l);
    });
  }

  void template(CommandSource src, String[] a) {
    Templates tp = mgr.templates();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
    switch (op) {
      case "save" -> {
        String usage = I18n.tr("serveradmincommands.mc_template_save_mitwelt");
        String tname = CommandSupport.arg(a, 2, usage);
        Templates.checkName(tname);
        ManagedServer s = mgr.get(CommandSupport.arg(a, 3, usage));
        if (s == null) {
          throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
        }
        boolean withWorld = a.length > 4 && (a[4].equalsIgnoreCase("mitwelt") || a[4].equalsIgnoreCase("withworld"));
        if (withWorld && (s.running || mgr.isPending(s.name))) {
          throw new UserException(I18n.tr("serveradmincommands.mit_welt_nur_wenn_server", "name", s.name));
        }
        Map<String, String> opts = new LinkedHashMap<>(s.options);
        opts.remove("template");
        if (withWorld) {
          opts.remove("map");
          opts.remove("seed");
        }
        Templates.Template t = new Templates.Template(tname, s.type.id(), s.version, s.ram, opts,
            true, withWorld, s.name, System.currentTimeMillis());
        src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.speichere_vorlage_aus", "tname", tname, "name", s.name, "value", (withWorld ? I18n.tr("serveradmincommands.mit_welt") : ""))));
        try {
          tp.save(t);
        } catch (java.io.IOException e) {
          throw new UserException(I18n.tr("serveradmincommands.speichern_fehlgeschlagen", "message", e.getMessage()));
        }
        mgr.worlds().snapshotTemplate(s.name, tname, withWorld).whenComplete((v, err) -> src.sendRichMessage(err == null
            ? Msg.ok(I18n.tr("serveradmincommands.vorlage_gespeichert_neu_erstellen_mc", "tname", tname, "tname2", tname, "tname3", tname))
            : Msg.error(Msg.describe(err))));
      }
      case "create" -> {
        String usage = I18n.tr("serveradmincommands.mc_template_create_version_key");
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
        mgr.creator().validate(new ServerManager.CreateRequest("vorlagen-test", type, version,
            opts.getOrDefault("ram", mgr.settings().defaultRam()).toUpperCase(Locale.ROOT), CommandSupport.who(src), opts));
        try {
          tp.save(new Templates.Template(tname, type.id(), version,
              opts.containsKey("ram") ? opts.get("ram").toUpperCase(Locale.ROOT) : null, opts, false,
              false, null, System.currentTimeMillis()));
        } catch (java.io.IOException e) {
          throw new UserException(I18n.tr("serveradmincommands.speichern_fehlgeschlagen", "message", e.getMessage()));
        }
        src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.vorlage_gespeichert", "tname", tname)));
      }
      case "delete", "remove" -> {
        String tname = CommandSupport.arg(a, 2, I18n.tr("serveradmincommands.mc_template_delete"));
        if (tp.get(tname) == null) {
          throw new UserException(I18n.tr("serveradmincommands.vorlage_gibt_es_nicht"));
        }
        try {
          tp.delete(tname);
        } catch (java.io.IOException e) {
          throw new UserException(I18n.tr("serveradmincommands.loeschen_fehlgeschlagen", "message", e.getMessage()));
        }
        src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.vorlage_geloescht", "tname", tname)));
      }
      default -> {
        List<Templates.Template> list = tp.list();
        List<String> l = new ArrayList<>();
        l.add(I18n.tr("serveradmincommands.vorlagen", "size", list.size()));
        if (list.isEmpty()) {
          l.add(I18n.tr("serveradmincommands.noch_keine_aus_einem_server"));
        }
        for (Templates.Template t : list) {
          String extra = t.hasFiles() ? (t.withWorld() ? I18n.tr("serveradmincommands.dateien_welt") : I18n.tr("serveradmincommands.dateien")) : "";
          String map = t.options().containsKey("map") ? " · Map" : "";
          l.add(I18n.tr("serveradmincommands.erstellen", "t", t.name(), "type", t.type(), "version", t.version(), "value", (t.ram() != null ? " · " + t.ram() : ""), "extra", extra, "map", map, "t2", t.name()));
        }
        CommandSupport.send(src, l);
      }
    }
  }

  void cloneCmd(CommandSource src, String[] a) {
    String usage = I18n.tr("serveradmincommands.mc_clone");
    String from = CommandSupport.arg(a, 1, usage);
    String to = CommandSupport.arg(a, 2, usage);
    CompletableFuture<RegisteredServer> f = mgr.cloneServer(from, to, CommandSupport.who(src),
        m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
    src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.klone", "from", from, "to", to)));
    if (src instanceof Player p) {
      mgr.routing().connectWhenReady(p, to, f);
    } else {
      f.whenComplete((rs, err) -> src.sendRichMessage(err == null
          ? Msg.ok(I18n.tr("serveradmincommands.laeuft", "to", to)) : Msg.error(Msg.describe(err))));
    }
  }

  void reset(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("serveradmincommands.mc_reset_confirm"));
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
    }
    if (a.length < 3 || !a[2].equalsIgnoreCase("confirm")) {
      String how = s.options.containsKey("map") ? I18n.tr("serveradmincommands.map_wird_neu_eingesetzt")
          : I18n.tr("serveradmincommands.es_wird_neue_welt_erzeugt");
      src.sendRichMessage(Msg.error(I18n.tr("serveradmincommands.loescht_welt_von_ja_zuruecksetzen", "name", name, "how", how, "name2", name)));
      return;
    }
    mgr.worlds().reset(name, m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(I18n.tr("serveradmincommands.ist_zurueckgesetzt_starten_beitreten", "name", name, "name2", name))
            : Msg.error(Msg.describe(err))));
  }

  void mapCmd(CommandSource src, String[] a) {
    String usage = I18n.tr("serveradmincommands.mc_map");
    String name = CommandSupport.arg(a, 1, usage);
    if (a.length < 3) {
      throw new UserException(I18n.tr("serveradmincommands.benutzung", "usage", usage));
    }
    mgr.worlds().replaceMap(name, a[2], m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((v, err) ->
        src.sendRichMessage(err == null ? Msg.ok(I18n.tr("serveradmincommands.neue_map_fuer_eingesetzt_alte", "name", name)) : Msg.error(Msg.describe(err))));
  }

  void plugins(CommandSource src, String[] a) {
    String usage = I18n.tr("serveradmincommands.mc_plugins_list_search_add");
    String name = CommandSupport.arg(a, 1, usage);
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
    }
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "list";
    String what = PluginBrowser.usesPlugins(s) ? "Plugins" : "Mods";
    String restartHint = s.running ? I18n.tr("serveradmincommands.jetzt_neu_starten", "name", name) : "";
    switch (op) {
      case "search" -> {
        if (a.length < 4) {
          throw new UserException(I18n.tr("serveradmincommands.benutzung_mc_plugins_search", "name", name));
        }
        String q = String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length));
        mgr.plugins().pluginSearch(name, q).whenComplete((hits, err) -> {
          if (err != null) {
            src.sendRichMessage(Msg.error(Msg.describe(err)));
            return;
          }
          List<String> l = new ArrayList<>();
          l.add(I18n.tr("serveradmincommands.fuer", "what", what, "name", name, "q", Msg.esc(q)));
          if (hits.isEmpty()) {
            l.add(I18n.tr("serveradmincommands.nichts_gefunden_fuer_diese_version"));
          }
          for (PluginBrowser.Hit h : hits) {
            l.add(I18n.tr("serveradmincommands.k", "name", name, "slug", h.slug(), "title", Msg.esc(h.title()), "value", h.downloads() / 1000, "description", Msg.esc(h.description())));
          }
          CommandSupport.send(src, l);
        });
      }
      case "add", "install" -> {
        String slug = CommandSupport.arg(a, 3, I18n.tr("serveradmincommands.mc_plugins_add", "name", name));
        src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.installiere", "slug", Msg.esc(slug))));
        mgr.plugins().pluginInstall(name, slug).whenComplete((file, err) -> src.sendRichMessage(err == null
            ? Msg.ok(I18n.tr("serveradmincommands.installiert_aktiv_nach_dem_naechsten", "file", Msg.esc(file), "restartHint", restartHint))
            : Msg.error(Msg.describe(err))));
      }
      case "remove", "rm" -> {
        if (a.length < 4) {
          throw new UserException(I18n.tr("serveradmincommands.benutzung_mc_plugins_remove", "name", name));
        }
        String file = String.join(" ", java.util.Arrays.copyOfRange(a, 3, a.length));
        boolean ok = mgr.plugins().removePlugin(name, file);
        src.sendRichMessage(ok ? Msg.ok(I18n.tr("serveradmincommands.entfernt_wirkt_nach_dem_naechsten", "file", Msg.esc(file), "restartHint", restartHint))
            : Msg.error(I18n.tr("serveradmincommands.datei_nicht_gefunden")));
      }
      default -> {
        List<String> files = mgr.plugins().installedPlugins(name);
        List<String> l = new ArrayList<>();
        l.add(I18n.tr("serveradmincommands.auf_suchen", "what", what, "name", name, "size", files.size(), "name2", name));
        for (String f : files) {
          l.add(I18n.tr("serveradmincommands.entfernen", "f", Msg.esc(f), "name", name, "replace", f.replace("'", "")));
        }
        CommandSupport.send(src, l);
      }
    }
  }

  void restartCmd(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("serveradmincommands.mc_restart_sekunden"));
    int delay = 10;
    if (a.length > 2) {
      try {
        delay = Integer.parseInt(a[2]);
      } catch (NumberFormatException e) {
        throw new UserException(I18n.tr("serveradmincommands.sekunden_muessen_zahl_sein"));
      }
    }
    src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.neustart_von_in_s_angekuendigt", "name", name, "delay", delay)));
    mgr.schedules().restart(name, delay, I18n.tr("serveradmincommands.von", "who", CommandSupport.who(src))).whenComplete((v, err) -> src.sendRichMessage(err == null
        ? Msg.ok(I18n.tr("serveradmincommands.ist_neu_gestartet", "name", name)) : Msg.error(Msg.describe(err))));
  }

  /** /mc pregen &lt;server&gt; [stop] – Stand der Vorgenerierung bzw. abbrechen. */
  void pregen(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("serveradmincommands.mc_pregen_stop"));
    if (mgr.get(name) == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
    }
    if (a.length > 2 && a[2].equalsIgnoreCase("stop")) {
      mgr.pregen().cancelPregen(name).whenComplete((v, err) -> src.sendRichMessage(err == null
          ? Msg.ok(I18n.tr("serveradmincommands.vorgenerierung_von_abgebrochen_server_ist", "name", name))
          : Msg.error(Msg.describe(err))));
      return;
    }
    String t = mgr.pregen().pregenText(name);
    src.sendRichMessage(t == null
        ? Msg.info(I18n.tr("serveradmincommands.auf_laeuft_keine_vorgenerierung_beim", "name", name))
        : Msg.info(I18n.tr("serveradmincommands.wird_vorgeneriert_abbrechen", "name", name, "t", Msg.esc(t), "name2", name)));
  }

  /**
   * /mc packs · /mc packs &lt;server&gt; [on|off &lt;paket&gt;] · /mc packs create &lt;name&gt; &lt;projekte&gt; ·
   * delete &lt;id&gt;.
   */
  void packs(CommandSource src, String[] a) {
    PluginPacks pk = mgr.packs();
    if (pk == null) {
      throw new UserException(I18n.tr("serveradmincommands.pakete_sind_noch_nicht_bereit"));
    }
    if (a.length < 2) {
      List<String> l = new ArrayList<>();
      l.add(I18n.tr("serveradmincommands.pakete_an_aus_je_server"));
      for (PluginPacks.Pack p : pk.all()) {
        String items = p.builtin()
            ? I18n.tr("serveradmincommands.plugins_fabric_neoforge", "listOr", CommandSupport.listOr(p.items().get("plugin")), "listOr2", CommandSupport.listOr(p.items().get("fabric")), "listOr3", CommandSupport.listOr(p.items().get("neoforge")))
            : String.join(", ", p.items().get("any"));
        l.add(" <aqua>" + p.id() + "</aqua> <white>" + Msg.esc(p.name()) + "</white>" + (p.builtin() ? "" : I18n.tr("serveradmincommands.eigenes")));
        l.add("   <gray>" + Msg.esc(items) + "</gray>");
      }
      CommandSupport.send(src, l);
      return;
    }
    String first = a[1].toLowerCase(Locale.ROOT);
    if (first.equals("create") || first.equals("neu")) {
      if (a.length < 4) {
        throw new UserException(I18n.tr("serveradmincommands.benutzung_mc_packs_create"));
      }
      PluginPacks.Pack p = pk.saveCustom(a[2], "", List.of(CommandSupport.joinFrom(a, 3)), null);
      src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.paket_angelegt", "p", p.id(), "join", Msg.esc(String.join(", ", p.items().get("any"))))));
      return;
    }
    if (first.equals("delete") || first.equals("löschen")) {
      String id = CommandSupport.arg(a, 2, I18n.tr("serveradmincommands.mc_packs_delete"));
      pk.deleteCustom(id.toLowerCase(Locale.ROOT));
      src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.paket_geloescht_bleibt_auf_servern", "id", id)));
      return;
    }
    ManagedServer s = mgr.get(first);
    if (s == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht_benutzung"));
    }
    if (a.length >= 4 && (a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("off"))) {
      boolean on = a[2].equalsIgnoreCase("on");
      String id = a[3].toLowerCase(Locale.ROOT);
      src.sendRichMessage(Msg.info(I18n.tr("serveradmincommands.auf", "value", ((on ? I18n.tr("serveradmincommands.schalte") : I18n.tr("serveradmincommands.entferne")) + id), "name", s.name)));
      mgr.plugins().setPack(s.name, id, on, m -> { }).whenComplete((r, err) -> {
        if (err != null) {
          src.sendRichMessage(Msg.error(Msg.describe(err)));
          return;
        }
        src.sendRichMessage(Msg.ok(I18n.tr("serveradmincommands.paket_auf", "id", id, "value", (on ? I18n.tr("serveradmincommands.an") : I18n.tr("serveradmincommands.aus")), "name", s.name, "r", Msg.esc(r.text()), "value2", (s.running ? I18n.tr("serveradmincommands.jetzt_neu_starten", "name", s.name)
                : ""))));
      });
      return;
    }
    java.util.Set<String> on = state.serverPacks(s.name);
    String pf = PluginPacks.platform(s);
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("serveradmincommands.pakete_auf", "name", s.name, "value", (pf == null ? I18n.tr("serveradmincommands.kann_keine_plugins_mods_laden") : pf)));
    for (PluginPacks.Pack p : pk.all()) {
      boolean enabled = on.contains(p.id());
      List<String> items = PluginPacks.itemsFor(p, s);
      l.add(" " + (enabled ? "<green>●</green>" : "<gray>○</gray>") + " <white>" + Msg.esc(p.name()) + "</white> <gray>"
          + Msg.esc(items.isEmpty() ? I18n.tr("serveradmincommands.hier_nichts_noetig") : String.join(", ", items)) + "</gray> "
          + "<click:run_command:'/mc packs " + s.name + (enabled ? " off " : " on ") + p.id() + "'>"
          + (enabled ? I18n.tr("serveradmincommands.aus_2") : I18n.tr("serveradmincommands.an_2")) + "</click>");
    }
    CommandSupport.send(src, l);
  }

  /**
   * /mc rules &lt;server&gt; [regel wert | difficulty|time|weather wert] – Spielregeln über RCON. Ohne
   * Regel: Liste mit Schaltern zum Anklicken.
   */
  void rules(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("rules.usage"));
    ManagedServer s = mgr.get(name.toLowerCase(java.util.Locale.ROOT));
    if (s == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
    }
    var gr = mgr.gameRules();
    String what = a.length > 2 ? a[2].toLowerCase(java.util.Locale.ROOT) : null;
    String value = a.length > 3 ? a[3] : null;
    if (what != null && value == null) {
      throw new UserException(I18n.tr("rules.usage"));
    }
    mgr.executor().execute(() -> {
      try {
        if (what == null) {
          showRules(src, s, gr.read(s));
          return;
        }
        switch (what) {
          case "difficulty", "schwierigkeit" -> gr.difficulty(s, value);
          case "time", "zeit" -> gr.time(s, value);
          case "weather", "wetter" -> gr.weather(s, value);
          default -> gr.set(s, what, value);
        }
        src.sendRichMessage(Msg.ok(I18n.tr("rules.set", "name", s.name, "what", what, "value", Msg.esc(value))));
      } catch (UserException | java.io.IOException e) {
        src.sendRichMessage(Msg.error(Msg.esc(e.getMessage())));
      }
    });
  }

  private static void showRules(CommandSource src, ManagedServer s, java.util.Map<String, Object> d) {
    StringBuilder sb = new StringBuilder(I18n.tr("rules.header", "name", s.name));
    String diff = String.valueOf(d.get("difficulty"));
    sb.append("\n").append(I18n.tr("rules.difficulty_line", "value", diff));
    for (String v : de.oppermann.mcnet.server.GameRules.DIFFICULTIES) {
      sb.append(" <click:run_command:'/mc rules ").append(s.name).append(" difficulty ").append(v).append("'>")
          .append(v.equals(diff) ? "<green>[" : "<gray>[").append(v).append("]</click>");
    }
    for (Object o : de.oppermann.mcnet.common.Json.arr(d.get("rules"))) {
      var r = de.oppermann.mcnet.common.Json.obj(o);
      String id = String.valueOf(r.get("id"));
      String v = String.valueOf(r.get("value"));
      sb.append("\n <gray>").append(Msg.esc(String.valueOf(r.get("label")))).append(":</gray> ");
      if ("flag".equals(r.get("type"))) {
        boolean on = "true".equals(v);
        sb.append("<click:run_command:'/mc rules ").append(s.name).append(' ').append(id).append(' ').append(!on).append("'>")
            .append(on ? "<green>[" + I18n.tr("common.on") + "]" : "<red>[" + I18n.tr("common.off") + "]").append("</click>");
      } else {
        sb.append("<click:suggest_command:'/mc rules ").append(s.name).append(' ').append(id).append(" '><aqua>[")
            .append(v).append("]</aqua></click>");
      }
    }
    src.sendRichMessage(sb.toString());
  }

  void always(CommandSource src, String[] a) {
    String name = CommandSupport.arg(a, 1, I18n.tr("serveradmincommands.mc_always_on_off"));
    if (mgr.get(name) == null) {
      throw new UserException(I18n.tr("serveradmincommands.server_gibt_es_nicht"));
    }
    boolean on = a.length < 3 || a[2].equalsIgnoreCase("on");
    state.setAlwaysOn(name, on);
    src.sendRichMessage(Msg.ok(name + (on ? I18n.tr("serveradmincommands.bleibt_jetzt_immer_an_kein")
        : I18n.tr("serveradmincommands.schlaeft_wieder_wenn_er_leer"))));
  }
}
