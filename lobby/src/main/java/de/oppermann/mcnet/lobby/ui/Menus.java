package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyConfig;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.bridge.ProxyBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Alle Kisten-Menüs: Serverauswahl und Admin-Bereich. */
public final class Menus {
  private final ParkourMenus parkourMenus = new ParkourMenus(this);

  private final ModerationMenus moderationMenus = new ModerationMenus(this);

  private final SetupMenus setupMenus = new SetupMenus(this);

  final ObjectMenus objectMenus = new ObjectMenus(this);

  final ServerMenus serverMenus = new ServerMenus(this);
  final RulesMenu rules = new RulesMenu(this);

  final LobbyPlugin plugin;

  static final List<String> DURATIONS = List.of("30m", "1h", "6h", "1d", "3d", "7d", "30d", "perm");

  public Menus(LobbyPlugin plugin) {
    this.plugin = plugin;
  }

  ProxyBridge bridge() {
    return plugin.bridge();
  }

  // ---------------------------------------------------------------- Serverauswahl (Kompass)

  // ---------------------------------------------------------------- Admin-Hauptmenü

  public void openAdmin(Player p) {
    plugin.withMeta(p, meta -> {
      if (!Boolean.TRUE.equals(meta.get("admin"))) {
        if (Boolean.TRUE.equals(meta.get("staff"))) {
          moderationMenus.openModeration(p);
        } else {
          p.sendRichMessage(Text.PREFIX + I18n.tr("menus.nur_fuer_admins"));
        }
        return;
      }
      Gui gui = new Gui(3, I18n.tr("menus.admin"));
      gui.set(2, Text.item(Material.SHIELD, I18n.tr("menus.moderation"),
          I18n.tr("menus.spieler_bestrafen_reports_aktive_strafen")), moderationMenus::openModeration);
      gui.set(6, Text.item(Material.FEATHER, I18n.tr("menus.parkour"),
          I18n.tr("menus.strecken_anlegen_start_checkpoints_ziel")), parkourMenus::openParkourAdmin);
      gui.set(20, Text.item(Material.IRON_PICKAXE, I18n.tr("menus.wartung"),
          I18n.tr("menus.netzwerk_oder_einzelne_server_sperren")), this::openMaintenance);
      gui.set(24, Text.item(Material.FILLED_MAP, I18n.tr("menus.live_karten"),
          I18n.tr("menus.karte_pro_server_und_ausschalten")), this::openLiveMaps);
      gui.set(10, Text.item(Material.COMPARATOR, I18n.tr("menus.server_verwalten"),
          I18n.tr("menus.starten_stoppen_logs_loeschen")), serverMenus::openManage);
      gui.set(12, Text.item(Material.REDSTONE, I18n.tr("menus.netzwerk_limits"),
          I18n.tr("menus.max_server_ram_idle_zeit")), this::openSettings);
      gui.set(14, Text.item(Material.PLAYER_HEAD, I18n.tr("menus.spieler_rechte"),
          I18n.tr("menus.whitelist_admins_op")), this::openPlayers);
      gui.set(16, Text.item(Material.SUNFLOWER, I18n.tr("menus.lobby"),
          I18n.tr("menus.spawn_zeit_wetter_baumodus")), this::openLobby);
      gui.set(4, Text.item(Material.END_PORTAL_FRAME, I18n.tr("menus.portale_npcs_orte"),
          I18n.tr("menus.wegweiser_zu_den_servern_bauen")), objectMenus::openObjects);
      gui.set(18, Text.item(Material.WRITABLE_BOOK, I18n.tr("menus.einrichtung"),
          I18n.tr("menus.schritt_fuer_schritt_server_regeln")), setupMenus::openSetup);
      gui.set(22, Text.item(Material.BARRIER, I18n.tr("menus.schliessen")), Player::closeInventory);
      gui.open(p);
    });
  }

  Gui.Action back() {
    return this::openAdmin;
  }

  // ---------------------------------------------------------------- Server verwalten

  // ---------------------------------------------------------------- Plugins / Mods

  // ---------------------------------------------------------------- Vorlagen

  // ---------------------------------------------------------------- Netzwerk-Limits

  void openSettings(Player p) {
    p.closeInventory();
    plugin.withMeta(p, meta -> bridge().request(p, "settings", null,
        s -> plugin.dialogs().settings(p, s, Boolean.TRUE.equals(meta.get("dialogs")))));
  }

  // ---------------------------------------------------------------- Spieler & Rechte

  void openPlayers(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "whitelist", null, wl -> {
      boolean dialogs = Boolean.TRUE.equals(meta.get("dialogs"));
      boolean on = Boolean.TRUE.equals(wl.get("enabled"));
      int count = Json.arr(wl.get("players")).size();
      Gui gui = new Gui(3, I18n.tr("menus.spieler_rechte_2"));
      gui.set(10, Text.item(on ? Material.LIME_DYE : Material.GRAY_DYE,
          I18n.tr("menus.whitelist", "value", (on ? I18n.tr("menus.an") : I18n.tr("menus.aus"))),
          I18n.tr("menus.klick_zum", "value", (on ? I18n.tr("menus.ausschalten") : I18n.tr("menus.einschalten"))), I18n.tr("menus.admins_kommen_immer_rein")), pl -> {
            bridge().cmd(pl, "whitelist", on ? "off" : "on");
            plugin.later(() -> openPlayers(pl), 10);
          });
      gui.set(11, Text.item(Material.PAPER, I18n.tr("menus.whitelist_anzeigen"),
          I18n.tr("menus.spieler", "count", count), I18n.tr("menus.klick_auf_einen_spieler_entfernt")), this::openWhitelist);
      gui.set(12, Text.item(Material.EMERALD, I18n.tr("menus.spieler_hinzufuegen")), pl -> {
        pl.closeInventory();
        plugin.dialogs().prompt(pl, dialogs, I18n.tr("menus.spieler_zur_whitelist"), "Spielername",
            "/mc whitelist add ", n -> bridge().cmd(pl, "whitelist", "add", n));
      });
      gui.set(14, Text.item(Material.GOLDEN_HELMET, I18n.tr("menus.admins"),
          I18n.tr("menus.anzeigen_hinzufuegen_entfernen")), this::openAdmins);
      gui.set(16, Text.item(Material.NETHER_STAR, I18n.tr("menus.op_vergeben"),
          I18n.tr("menus.in_lobby_oder_auf_einem")), pl -> {
            pl.closeInventory();
            bridge().request(pl, "servers", null, data -> {
              List<String> names = new ArrayList<>();
              for (Map<String, Object> srv : MenuSupport.servers(data)) {
                if ("running".equals(MenuSupport.s(srv, "status"))) {
                  names.add(MenuSupport.s(srv, "name"));
                }
              }
              plugin.dialogs().op(pl, dialogs, names);
            });
          });
      gui.set(22, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), back());
      gui.open(p);
    }));
  }

  private void openWhitelist(Player p) {
    bridge().request(p, "whitelist", null, wl -> {
      Gui gui = new Gui(6, I18n.tr("menus.whitelist_2"));
      int slot = 0;
      for (Object o : Json.arr(wl.get("players"))) {
        String name = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.NAME_TAG, "<white>" + name, I18n.tr("menus.klick_entfernen")),
            pl -> {
              bridge().cmd(pl, "whitelist", "remove", name);
              plugin.later(() -> openWhitelist(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), this::openPlayers);
      gui.open(p);
    });
  }

  private void openAdmins(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "admins", null, data -> {
      boolean dialogs = Boolean.TRUE.equals(meta.get("dialogs"));
      Gui gui = new Gui(6, I18n.tr("menus.admins_2"));
      int slot = 0;
      for (Object o : Json.arr(data.get("fixed"))) {
        gui.set(slot++, Text.item(Material.GOLDEN_HELMET, "<gold>" + o,
            I18n.tr("menus.aus_env_mcnet_admins"), I18n.tr("menus.nur_dort_aenderbar")), null);
      }
      for (Object o : Json.arr(data.get("extra"))) {
        String name = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.NAME_TAG, "<white>" + name, I18n.tr("menus.klick_admin_entziehen")),
            pl -> {
              bridge().cmd(pl, "admins", "remove", name);
              plugin.later(() -> openAdmins(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), this::openPlayers);
      gui.set(49, Text.item(Material.EMERALD, I18n.tr("menus.admin_hinzufuegen")), pl -> {
        pl.closeInventory();
        plugin.dialogs().prompt(pl, dialogs, I18n.tr("menus.neuer_admin"), "Spielername", "/mc admins add ",
            n -> bridge().cmd(pl, "admins", "add", n));
      });
      gui.open(p);
    }));
  }

  // ---------------------------------------------------------------- Portale, NPCs & Orte

  // ---------------------------------------------------------------- Lobby

  void openLobby(Player p) {
    LobbyConfig cfg = plugin.config();
    long t = cfg.timeLock();
    String time = t < 0 ? I18n.tr("menus.time.normal") : t == 6000 ? I18n.tr("menus.time.noon")
        : t == 12500 ? I18n.tr("menus.time.sunset") : t == 18000 ? I18n.tr("menus.time.night") : t + " Ticks";
    Gui gui = new Gui(3, I18n.tr("menus.lobby_2"));
    gui.set(10, Text.item(Material.RECOVERY_COMPASS, I18n.tr("menus.spawn_hier_setzen"),
        I18n.tr("menus.deine_aktuelle_position_und_blickrichtung")), pl -> {
          cfg.setSpawn(pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + I18n.tr("menus.spawn_gesetzt"));
          pl.closeInventory();
        });
    gui.set(11, Text.item(Material.CLOCK, I18n.tr("menus.zeit", "time", time),
        I18n.tr("menus.klick_normal_mittag_sonnenuntergang_nacht")), pl -> {
          long next = t < 0 ? 6000 : t == 6000 ? 12500 : t == 12500 ? 18000 : -1;
          cfg.setTimeLock(next);
          plugin.applyWorldLock();
          openLobby(pl);
        });
    gui.set(12, Text.item(Material.WATER_BUCKET, I18n.tr("menus.immer_klares_wetter", "value", (cfg.clearWeather() ? I18n.tr("menus.an") : I18n.tr("menus.aus")))), pl -> {
          cfg.setClearWeather(!cfg.clearWeather());
          plugin.applyWorldLock();
          openLobby(pl);
        });
    gui.set(14, Text.item(Material.OAK_SIGN, I18n.tr("menus.motd_aendern"),
        I18n.tr("menus.text_in_serverliste_minimessage")), pl -> openSettings(pl));
    boolean building = plugin.isBuilder(p);
    gui.set(16, Text.item(Material.BRICKS, I18n.tr("menus.baumodus", "value", (building ? I18n.tr("menus.an") : I18n.tr("menus.aus"))), I18n.tr("menus.kreativ_schutz_aus_nur_fuer")), pl -> {
          plugin.toggleBuild(pl);
          openLobby(pl);
        });
    gui.set(22, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), back());
    gui.open(p);
  }

  // ---------------------------------------------------------------- Wartung

  void openMaintenance(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "moderation", null, data -> {
      Map<String, Object> mt = Json.obj(data.get("maintenance"));
      Map<String, Object> net = mt.get("network") == null ? null : Json.obj(mt.get("network"));
      Map<String, Object> servers = Json.obj(mt.get("servers"));
      Gui gui = new Gui(3, I18n.tr("menus.wartung_2"));
      gui.set(11, Text.item(net == null ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
          I18n.tr("menus.ganzes_netzwerk", "value", (net == null ? I18n.tr("menus.offen") : I18n.tr("menus.wartung_3"))),
          net == null ? I18n.tr("menus.alle_spieler_ausser_team_werden") : I18n.tr("menus.wartung_4", "s", Text.esc(MenuSupport.s(net, "untilText")), "value", (net.get("reason") == null ? "" : " – " + Text.esc(MenuSupport.s(net, "reason")))),
          I18n.tr("menus.klick", "value", (net == null ? I18n.tr("menus.wartung_starten") : I18n.tr("menus.wartung_beenden")))), pl -> {
            pl.closeInventory();
            if (net == null) {
              plugin.dialogs().maintenanceOn(pl, MenuSupport.dialogs(meta), null);
            } else {
              bridge().cmd(pl, "maintenance", "off");
            }
          });
      gui.set(15, Text.item(Material.COMPARATOR, I18n.tr("menus.einzelne_server"),
          servers.isEmpty() ? I18n.tr("menus.gerade_keiner_in_wartung") : I18n.tr("menus.in_wartung", "join", Text.esc(String.join(", ", servers.keySet()))),
          I18n.tr("menus.klick_server_verwalten_wartung")), serverMenus::openManage);
      gui.set(22, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), back());
      gui.open(p);
    }));
  }

  // ---------------------------------------------------------------- Live-Karten

  void openLiveMaps(Player p) {
    bridge().request(p, "servers", null, data -> {
      Gui gui = new Gui(6, I18n.tr("menus.live_karten_2"));
      String url = MenuSupport.s(data, "mapUrl");
      int slot = 0;
      int on = 0;
      for (Map<String, Object> srv : MenuSupport.servers(data)) {
        if (slot >= 45) {
          break;
        }
        String name = MenuSupport.s(srv, "name");
        boolean livemap = Boolean.TRUE.equals(srv.get("livemap"));
        on += livemap ? 1 : 0;
        gui.set(slot++, Text.item(livemap ? Material.FILLED_MAP : Material.GRAY_DYE,
            "<white><b>" + name + "</b> " + (livemap ? I18n.tr("menus.an") : I18n.tr("menus.aus")),
            MenuSupport.typeLine(srv),
            livemap ? I18n.tr("menus.spieler_oeffnen_sie_mit_map") : I18n.tr("menus.wird_beim_einschalten_im_hintergrund"),
            "",
            I18n.tr("menus.klick", "value", (livemap ? I18n.tr("menus.ausschalten_kacheln_werden_geloescht") : "einschalten"))), pl -> {
              bridge().cmd(pl, "livemap", name, livemap ? "off" : "on");
              plugin.later(() -> openLiveMaps(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("menus.zurueck")), back());
      if (!url.isEmpty()) {
        gui.set(49, Text.item(Material.COMPASS, I18n.tr("menus.karte_oeffnen"), on == 0 ? I18n.tr("menus.noch_keine_karte_eingeschaltet")
            : I18n.tr("menus.karte_eingeschaltet", "on", on, "value", (on == 1 ? "" : "n")), I18n.tr("menus.klick_link_im_chat")), pl -> {
              pl.closeInventory();
              pl.sendRichMessage(Text.PREFIX + I18n.tr("menus.live_karte", "replace", url.replace("'", ""), "url", Text.esc(url)));
            });
      }
      gui.set(53, Text.item(Material.CLOCK, I18n.tr("menus.aktualisieren")), this::openLiveMaps);
      gui.open(p);
    });
  }

  // ---------------------------------------------------------------- Einrichtungs-Assistent

  // ---------------------------------------------------------------- Moderation

  // ---------------------------------------------------------------- Parkour (Spieler)

  // ---------------------------------------------------------------- Parkour (Admin)

  public ServerMenus serverMenus() {
    return serverMenus;
  }

  ObjectMenus objectMenus() {
    return objectMenus;
  }

  public SetupMenus setupMenus() {
    return setupMenus;
  }

  ModerationMenus moderationMenus() {
    return moderationMenus;
  }

  public ParkourMenus parkourMenus() {
    return parkourMenus;
  }
}
