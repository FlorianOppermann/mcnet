package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Server-Menüs: Auswahl (Kompass), eigener Server, Verwaltung, Plugins/Mods, Vorlagen. */
public final class ServerMenus {

  private final Menus menus;

  ServerMenus(Menus menus) {
    this.menus = menus;
  }

  public void openServers(Player p) {
    menus.plugin.withMeta(p, meta -> openServers(p, meta));
  }

  private void openServers(Player p, Map<String, Object> meta) {
    menus.bridge().request(p, "servers", null, data -> {
      List<Map<String, Object>> list = MenuSupport.servers(data);
      Gui gui = new Gui(6, I18n.tr("servermenus.server_laufen", "data", data.get("running"), "data2", data.get("maxRunning")));
      int slot = 0;
      for (Map<String, Object> srv : list) {
        String name = MenuSupport.s(srv, "name");
        String status = MenuSupport.s(srv, "status");
        boolean own = Boolean.TRUE.equals(srv.get("own"));
        if (own) {
          gui.shift(slot, pl -> openOwn(pl, name));
        }
        gui.set(slot++, Text.item(MenuSupport.statusMaterial(status), "<white><b>" + name,
            MenuSupport.typeLine(srv),
            MenuSupport.statusText(status),
            I18n.tr("servermenus.spieler", "s", MenuSupport.s(srv, "players")),
            srv.containsKey("direct") ? I18n.tr("servermenus.direkt", "s", Text.esc(MenuSupport.s(srv, "direct"))) : "",
            srv.containsKey("directOnly") ? I18n.tr("servermenus.nur_per_direktverbindung_mehrspieler_menue") : "",
            srv.get("pregen") instanceof Map<?, ?> pg ? I18n.tr("servermenus.welt_wird_vorgeneriert", "pg", Text.esc(String.valueOf(pg.get("text")))) : "",
            Boolean.TRUE.equals(srv.get("playerServer")) ? I18n.tr("servermenus.spieler_server_von", "s", Text.esc(MenuSupport.s(srv, "owner")), "value", ("private".equals(MenuSupport.s(srv, "access")) ? I18n.tr("servermenus.privat") : "")) : "",
            MenuSupport.maintLine(srv),
            I18n.tr("servermenus.klick_beitreten"),
            own ? I18n.tr("servermenus.shift_klick_verwalten") : ""), pl -> {
              pl.closeInventory();
              menus.bridge().cmd(pl, "join", name);
            });
      }
      if (Boolean.TRUE.equals(meta.get("creator"))) {
        Object quota = meta.getOrDefault("quota", 0);
        boolean free = quota instanceof Number n && n.intValue() > 0;
        gui.set(49, Text.item(free ? Material.EMERALD : Material.GRAY_DYE,
            free ? I18n.tr("servermenus.eigener_server") : I18n.tr("servermenus.eigener_server_2"),
            free ? I18n.tr("servermenus.bis_ram_startet_privat", "s", MenuSupport.s(meta, "playerRam")) : I18n.tr("servermenus.du_hast_schon_deinen_server"),
            free ? I18n.tr("servermenus.freunde_einladen_invite_oder_shift") : I18n.tr("servermenus.shift_klick_auf_ihn_verwalten")),
            free ? this::newServer : null);
      }
      if (list.isEmpty()) {
        gui.set(22, Text.item(Material.PAPER, I18n.tr("servermenus.noch_keine_server"),
            menus.plugin.isAdmin(p) ? I18n.tr("servermenus.erstelle_einen_mit_dem_smaragd") : I18n.tr("servermenus.frag_einen_admin")), null);
      }
      if (menus.plugin.isAdmin(p)) {
        gui.set(49, Text.item(Material.EMERALD, I18n.tr("servermenus.neuer_server"), I18n.tr("servermenus.server_zusammenstellen")),
            this::newServer);
        gui.set(48, Text.item(Material.BOOKSHELF, I18n.tr("servermenus.aus_vorlage"), I18n.tr("servermenus.gespeicherte_vorlagen")),
            this::openTemplates);
      }
      gui.set(45, Text.item(Material.CLOCK, I18n.tr("servermenus.aktualisieren")), this::openServers);
      if (!menus.plugin.parkour().courses.isEmpty()) {
        gui.set(46, Text.item(Material.FEATHER, I18n.tr("servermenus.parkour"), I18n.tr("servermenus.strecken_in_lobby_mit_zeitmessung")),
            menus.parkourMenus()::openParkour);
      }
      gui.set(53, Text.item(Material.BARRIER, I18n.tr("servermenus.schliessen")), Player::closeInventory);
      gui.open(p);
    });
  }

  void newServer(Player p) {
    p.closeInventory();
    menus.plugin.withMeta(p, meta -> menus.plugin.dialogs().createServer(p, meta));
  }

  /** Verwaltung des eigenen Spieler-Servers. */
  void openOwn(Player p, String name) {
    menus.bridge().request(p, "servers", null, data -> {
      Map<String, Object> srv = null;
      for (Map<String, Object> x : MenuSupport.servers(data)) {
        if (name.equals(MenuSupport.s(x, "name"))) {
          srv = x;
        }
      }
      if (srv == null) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("servermenus.server_nicht_gefunden"));
        return;
      }
      boolean running = "running".equals(MenuSupport.s(srv, "status"));
      boolean priv = "private".equals(MenuSupport.s(srv, "access"));
      Gui gui = new Gui(3, I18n.tr("servermenus.dein_server", "name", name));
      gui.set(10, running
          ? Text.item(Material.RED_CONCRETE, I18n.tr("servermenus.stoppen"))
          : Text.item(Material.LIME_CONCRETE, I18n.tr("servermenus.starten_beitreten")), pl -> {
            pl.closeInventory();
            menus.bridge().cmd(pl, running ? "stop" : "join", name);
          });
      gui.set(11, Text.item(Material.REPEATER, I18n.tr("servermenus.neu_starten"), I18n.tr("servermenus.mit_30_s_countdown")), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "restart", name, "30");
      });
      Object members = srv.get("members");
      gui.set(13, Text.item(Material.PLAYER_HEAD, I18n.tr("servermenus.freunde_einladen"),
          I18n.tr("servermenus.eingeladen", "value", (members == null || Json.arr(members).isEmpty() ? I18n.tr("servermenus.nobody")
              : Text.esc(String.join(", ", Json.arr(members).stream().map(String::valueOf).toList())))),
          I18n.tr("servermenus.eingeladene_duerfen_auch_ohne_whitelist")), pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().invite(pl, MenuSupport.dialogs(meta), name));
          });
      gui.set(14, Text.item(Material.TRIPWIRE_HOOK, priv ? I18n.tr("servermenus.privat_nur_eingeladene") : I18n.tr("servermenus.offen_fuer_alle"),
          I18n.tr("servermenus.klick", "value", (priv ? I18n.tr("servermenus.fuer_alle_oeffnen") : I18n.tr("servermenus.privat_machen")))), pl -> {
            menus.bridge().cmd(pl, "access", name, priv ? "open" : "private");
            menus.plugin.later(() -> openOwn(pl, name), 10);
          });
      gui.set(15, Text.item(Material.DIAMOND, I18n.tr("servermenus.mich_zum_op_machen"), running ? "" : I18n.tr("servermenus.server_muss_laufen")), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "op", name, pl.getName());
      });
      gui.set(16, Text.item(Material.TNT, I18n.tr("servermenus.server_loeschen"), I18n.tr("servermenus.welt_und_alles_endgueltig")), pl -> {
        Gui c = new Gui(3, I18n.tr("servermenus.wirklich_loeschen", "name", name));
        c.set(11, Text.item(Material.RED_CONCRETE, I18n.tr("servermenus.ja_endgueltig_loeschen")), x -> {
          x.closeInventory();
          menus.bridge().cmd(x, "delete", name, "confirm");
        });
        c.set(15, Text.item(Material.LIME_CONCRETE, I18n.tr("servermenus.nein_behalten")), x -> openOwn(x, name));
        c.open(pl);
      });
      gui.set(12, Text.item(Material.COMPARATOR, I18n.tr("rulesmenu.item"), I18n.tr("rulesmenu.item_lore"),
          running ? "" : I18n.tr("servermenus.server_muss_laufen_2")), pl -> menus.rules.open(pl, name, x -> openOwn(x, name)));
      gui.set(22, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), this::openServers);
      gui.open(p);
    });
  }

  void openManage(Player p) {
    menus.bridge().request(p, "servers", null, data -> {
      String host = data.containsKey("hostFreeMb") ? String.format(I18n.locale(),
          I18n.tr("servermenus.1f_gb_ram_frei"), ((Number) data.get("hostFreeMb")).doubleValue() / 1024) : "";
      Gui gui = new Gui(6, I18n.tr("servermenus.server_verwalten", "host", host));
      int slot = 0;
      for (Map<String, Object> srv : MenuSupport.servers(data)) {
        String name = MenuSupport.s(srv, "name");
        String status = MenuSupport.s(srv, "status");
        gui.set(slot++, Text.item(MenuSupport.statusMaterial(status), "<white><b>" + name,
            MenuSupport.typeLine(srv) + " <gray>· " + MenuSupport.s(srv, "ram"),
            MenuSupport.statusText(status),
            MenuSupport.usageLine(srv),
            I18n.tr("servermenus.erstellt_von", "s", Text.esc(MenuSupport.s(srv, "owner"))),
            "",
            I18n.tr("servermenus.klick_verwalten")), pl -> openServer(pl, srv));
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), menus.back());
      gui.set(49, Text.item(Material.EMERALD, I18n.tr("servermenus.neuer_server")), this::newServer);
      gui.set(50, Text.item(Material.BOOKSHELF, I18n.tr("servermenus.vorlagen")), this::openTemplates);
      gui.set(53, Text.item(Material.CLOCK, I18n.tr("servermenus.aktualisieren")), this::openManage);
      gui.open(p);
    });
  }

  private void openServer(Player p, Map<String, Object> srv) {
    String name = MenuSupport.s(srv, "name");
    boolean running = "running".equals(MenuSupport.s(srv, "status"));
    Gui gui = new Gui(4, "<dark_red>" + name);
    boolean always = Boolean.TRUE.equals(srv.get("alwaysOn"));
    gui.set(19, Text.item(Material.BEACON, I18n.tr("servermenus.immer_an", "value", (always ? I18n.tr("servermenus.an") : I18n.tr("servermenus.aus"))),
        I18n.tr("servermenus.kein_schlafmodus_startet_automatisch")), pl -> {
          menus.bridge().cmd(pl, "always", name, always ? "off" : "on");
          menus.plugin.later(() -> openManage(pl), 10);
        });
    gui.set(20, Text.item(Material.REPEATER, I18n.tr("servermenus.neu_starten"), I18n.tr("servermenus.mit_30_s_countdown_im"),
        running ? "" : I18n.tr("servermenus.laeuft_gerade_nicht")), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "restart", name, "30");
        });
    gui.set(21, Text.item(Material.CHEST, I18n.tr("servermenus.plugins_mods"), I18n.tr("servermenus.installieren_und_entfernen")),
        pl -> openPlugins(pl, name));
    gui.set(23, Text.item(Material.SLIME_BALL, I18n.tr("servermenus.klonen"), I18n.tr("servermenus.kopie_samt_welt_server_gestoppt")),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().cloneServer(pl, MenuSupport.dialogs(meta), name));
        });
    gui.set(24, Text.item(Material.BOOKSHELF, I18n.tr("servermenus.als_vorlage_speichern")), pl -> {
      pl.closeInventory();
      menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().saveTemplate(pl, MenuSupport.dialogs(meta), name));
    });
    gui.set(25, Text.item(Material.TNT, I18n.tr("servermenus.welt_zuruecksetzen"),
        Boolean.TRUE.equals(srv.get("hasMap")) ? I18n.tr("servermenus.map_wird_neu_eingesetzt") : I18n.tr("servermenus.neue_welt_wird_erzeugt"),
        I18n.tr("servermenus.server_muss_gestoppt_sein")), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "reset", name);
        });
    gui.set(26, Text.item(Material.FILLED_MAP, I18n.tr("servermenus.neue_map"), I18n.tr("servermenus.link_zu_einer_map_zip"),
        I18n.tr("servermenus.server_muss_gestoppt_sein")), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().newMap(pl, MenuSupport.dialogs(meta), name));
        });
    gui.set(4, Text.item(MenuSupport.statusMaterial(MenuSupport.s(srv, "status")), "<white><b>" + name,
        MenuSupport.s(srv, "type") + " " + MenuSupport.ver(srv) + " · " + MenuSupport.s(srv, "ram"),
        MenuSupport.statusText(MenuSupport.s(srv, "status"))), null);
    gui.set(10, Text.item(Material.ENDER_PEARL, I18n.tr("servermenus.beitreten")), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "join", name);
    });
    gui.set(11, Text.item(Material.LIME_DYE, I18n.tr("servermenus.starten")), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "start", name);
    });
    gui.set(12, Text.item(Material.GRAY_DYE, I18n.tr("servermenus.stoppen_2"), I18n.tr("servermenus.spieler_kommen_in_lobby"),
        I18n.tr("servermenus.welt_bleibt_erhalten")), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "stop", name);
        });
    boolean chatOn = !Boolean.FALSE.equals(srv.get("chat"));
    gui.set(13, Text.item(chatOn ? Material.LIME_DYE : Material.GRAY_DYE,
        I18n.tr("servermenus.netzwerk_chat", "value", (chatOn ? I18n.tr("servermenus.an") : I18n.tr("servermenus.aus"))),
        I18n.tr("servermenus.klick_zum", "value", (chatOn ? I18n.tr("servermenus.abtrennen") : I18n.tr("servermenus.verbinden")))), pl -> {
          menus.bridge().cmd(pl, "chat", chatOn ? "off" : "on", name);
          menus.plugin.later(() -> openManage(pl), 10);
        });
    gui.set(14, Text.item(Material.BOOK, I18n.tr("servermenus.logs"), I18n.tr("servermenus.letzte_20_zeilen_im_chat")), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "logs", name, "20");
    });
    gui.set(15, Text.item(Material.NETHER_STAR, I18n.tr("servermenus.op_vergeben"), I18n.tr("servermenus.server_muss_laufen_2")),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), I18n.tr("servermenus.op_auf", "name", name), I18n.tr("dialogs.spielername"),
              "/mc op " + name + " ", n -> menus.bridge().cmd(pl, "op", name, n)));
        });
    gui.set(16, Text.item(Material.BARRIER, I18n.tr("servermenus.loeschen"), I18n.tr("servermenus.server_samt_welt_endgueltig")),
        pl -> confirmDelete(pl, name));
    boolean livemap = Boolean.TRUE.equals(srv.get("livemap"));
    gui.set(29, Text.item(Material.FILLED_MAP, I18n.tr("servermenus.live_karte", "value", (livemap ? I18n.tr("servermenus.an") : I18n.tr("servermenus.aus"))),
        livemap ? I18n.tr("servermenus.spieler_finden_sie_mit_map") : I18n.tr("servermenus.draufsicht_mit_spielern_im_browser"),
        I18n.tr("servermenus.klick", "value", (livemap ? I18n.tr("servermenus.turn_off") : I18n.tr("servermenus.turn_on")))), pl -> {
          menus.bridge().cmd(pl, "livemap", name, livemap ? "off" : "on");
          menus.plugin.later(() -> openManage(pl), 10);
        });
    boolean maint = srv.get("maintenance") != null;
    gui.set(28, Text.item(Material.IRON_PICKAXE, I18n.tr("servermenus.wartung", "value", (maint ? I18n.tr("servermenus.an_2") : I18n.tr("servermenus.aus_2"))),
        maint ? MenuSupport.maintLine(srv) : I18n.tr("servermenus.nur_admins_und_moderatoren_kommen"),
        I18n.tr("servermenus.klick", "value", (maint ? I18n.tr("servermenus.end") : I18n.tr("servermenus.turn_on")))), pl -> {
          pl.closeInventory();
          if (maint) {
            menus.bridge().cmd(pl, "maintenance", name, "off");
          } else {
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().maintenanceOn(pl, MenuSupport.dialogs(meta), name));
          }
        });
    gui.set(30, Text.item(Material.COMPARATOR, I18n.tr("rulesmenu.item"), I18n.tr("rulesmenu.item_lore"),
        running ? "" : I18n.tr("servermenus.server_muss_laufen_2")), pl -> menus.rules.open(pl, name, this::openManage));
    gui.set(31, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), this::openManage);
    gui.open(p);
  }

  void openPlugins(Player p, String server) {
    menus.bridge().request(p, "plugins", Map.of("server", server), data -> {
      String kind = MenuSupport.s(data, "kind");
      Gui gui = new Gui(6, "<dark_red>" + kind + " · " + server);
      int slot = 0;
      for (Object o : Json.arr(data.get("files"))) {
        String f = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.PAPER, "<white>" + Text.esc(f), I18n.tr("servermenus.klick_entfernen")), pl -> {
          menus.bridge().cmd(pl, "plugins", server, "remove", f);
          menus.plugin.later(() -> openPlugins(pl, server), 10);
        });
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), this::openManage);
      gui.set(49, Text.item(Material.SPYGLASS, I18n.tr("servermenus.auf_modrinth_suchen")), pl -> {
        pl.closeInventory();
        menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().pluginSearch(pl, MenuSupport.dialogs(meta), server,
            q -> openSearch(pl, server, q)));
      });
      if (Boolean.TRUE.equals(data.get("running"))) {
        gui.set(53, Text.item(Material.REPEATER, I18n.tr("servermenus.neu_starten"), I18n.tr("servermenus.damit_aenderungen_wirken")), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "restart", server, "30");
        });
      }
      gui.open(p);
    });
  }

  private void openSearch(Player p, String server, String query) {
    p.sendRichMessage(Text.PREFIX + I18n.tr("servermenus.suche", "query", Text.esc(query)));
    menus.bridge().request(p, "pluginsearch", Map.of("server", server, "query", query), data -> {
      Gui gui = new Gui(3, I18n.tr("servermenus.modrinth", "value", Text.esc(query.length() > 20 ? query.substring(0, 20) : query)));
      int slot = 0;
      for (Object o : Json.arr(data.get("hits"))) {
        Map<String, Object> h = Json.obj(o);
        String slug = MenuSupport.s(h, "slug");
        long dl = h.get("downloads") instanceof Number n ? n.longValue() : 0;
        gui.set(slot++, Text.item(Material.ENCHANTED_BOOK, "<white>" + Text.esc(MenuSupport.s(h, "title")),
            Text.esc(MenuSupport.s(h, "description")), I18n.tr("servermenus.k_downloads", "value", dl / 1000), "",
            I18n.tr("servermenus.klick_installieren")), pl -> {
              menus.bridge().cmd(pl, "plugins", server, "add", slug);
              menus.plugin.later(() -> openPlugins(pl, server), 40);
            });
        if (slot >= 18) {
          break;
        }
      }
      if (slot == 0) {
        gui.set(13, Text.item(Material.BARRIER, I18n.tr("servermenus.nichts_gefunden"), I18n.tr("servermenus.fuer_diese_version_diesen_loader")), null);
      }
      gui.set(22, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), pl -> openPlugins(pl, server));
      gui.open(p);
    });
  }

  void openTemplates(Player p) {
    menus.bridge().request(p, "templates", null, data -> {
      Gui gui = new Gui(6, I18n.tr("servermenus.vorlagen_2"));
      int slot = 0;
      for (Object o : Json.arr(data.get("templates"))) {
        Map<String, Object> t = Json.obj(o);
        String name = MenuSupport.s(t, "name");
        String extra = Boolean.TRUE.equals(t.get("world")) ? I18n.tr("servermenus.mit_welt")
            : Boolean.TRUE.equals(t.get("files")) ? I18n.tr("servermenus.mit_plugins_configs") : I18n.tr("servermenus.nur_einstellungen");
        if (slot >= 45) {
          break;
        }
        gui.shift(slot, pl -> {
          menus.bridge().cmd(pl, "template", "delete", name);
          menus.plugin.later(() -> openTemplates(pl), 10);
        });
        gui.set(slot++, Text.item(Material.KNOWLEDGE_BOOK, "<white><b>" + name,
            MenuSupport.s(t, "type") + " " + MenuSupport.s(t, "version") + (MenuSupport.s(t, "ram").isEmpty() ? "" : " · " + MenuSupport.s(t, "ram")),
            extra + (Boolean.TRUE.equals(t.get("map")) ? I18n.tr("servermenus.map") : ""), "",
            I18n.tr("servermenus.klick_server_daraus_erstellen"), I18n.tr("servermenus.shift_klick_loeschen")), pl -> {
              pl.closeInventory();
              menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().fromTemplate(pl, MenuSupport.dialogs(meta), name));
            });
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.PAPER, I18n.tr("servermenus.noch_keine_vorlagen"),
            I18n.tr("servermenus.server_verwalten_server_als_vorlage")), null);
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("servermenus.zurueck")), this::openManage);
      gui.open(p);
    });
  }

  private void confirmDelete(Player p, String name) {
    Gui gui = new Gui(3, I18n.tr("servermenus.wirklich_loeschen", "name", name));
    gui.set(11, Text.item(Material.RED_CONCRETE, I18n.tr("servermenus.ja_endgueltig_loeschen"),
        I18n.tr("servermenus.welt_und_einstellungen_sind_weg")), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "delete", name, "confirm");
        });
    gui.set(15, Text.item(Material.LIME_CONCRETE, I18n.tr("servermenus.nein_behalten")), this::openManage);
    gui.open(p);
  }
}
