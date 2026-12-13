package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyConfig;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.bridge.ProxyBridge;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Alle Kisten-Menüs: Serverauswahl und Admin-Bereich. */
public final class Menus {
  private final ParkourMenus parkourMenus = new ParkourMenus(this);

  private final ModerationMenus moderationMenus = new ModerationMenus(this);

  private final SetupMenus setupMenus = new SetupMenus(this);

  final ObjectMenus objectMenus = new ObjectMenus(this);

  final ServerMenus serverMenus = new ServerMenus(this);


  final LobbyPlugin plugin;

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
          p.sendRichMessage(Text.PREFIX + "<red>Nur für Admins.");
        }
        return;
      }
      Gui gui = new Gui(3, "<dark_red>Admin");
      gui.set(2, Text.item(Material.SHIELD, "<gold><b>Moderation",
          "Spieler bestrafen, Reports, aktive Strafen"), moderationMenus::openModeration);
      gui.set(6, Text.item(Material.FEATHER, "<green><b>Parkour",
          "Strecken anlegen: Start, Checkpoints, Ziel"), parkourMenus::openParkourAdmin);
      gui.set(20, Text.item(Material.IRON_PICKAXE, "<yellow><b>Wartung",
          "Netzwerk oder einzelne Server sperren"), this::openMaintenance);
      gui.set(24, Text.item(Material.FILLED_MAP, "<green><b>Live-Karten",
          "Karte pro Server ein- und ausschalten"), this::openLiveMaps);
      gui.set(10, Text.item(Material.COMPARATOR, "<aqua><b>Server verwalten",
          "Starten, stoppen, Logs, löschen"), serverMenus::openManage);
      gui.set(12, Text.item(Material.REDSTONE, "<aqua><b>Netzwerk-Limits",
          "Max. Server, RAM, Idle-Zeit, MOTD"), this::openSettings);
      gui.set(14, Text.item(Material.PLAYER_HEAD, "<aqua><b>Spieler & Rechte",
          "Whitelist, Admins, OP"), this::openPlayers);
      gui.set(16, Text.item(Material.SUNFLOWER, "<aqua><b>Lobby",
          "Spawn, Zeit, Wetter, Baumodus"), this::openLobby);
      gui.set(4, Text.item(Material.END_PORTAL_FRAME, "<aqua><b>Portale, NPCs & Orte",
          "Wegweiser zu den Servern bauen"), objectMenus::openObjects);
      gui.set(18, Text.item(Material.WRITABLE_BOOK, "<green><b>Einrichtung",
          "Schritt für Schritt: Server, Regeln, Lobby, Extras"), setupMenus::openSetup);
      gui.set(22, Text.item(Material.BARRIER, "<red>Schließen"), Player::closeInventory);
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
      Gui gui = new Gui(3, "<dark_red>Spieler & Rechte");
      gui.set(10, Text.item(on ? Material.LIME_DYE : Material.GRAY_DYE,
          "<white><b>Whitelist: " + (on ? "<green>AN" : "<red>AUS"),
          "Klick zum " + (on ? "Ausschalten" : "Einschalten"), "Admins kommen immer rein"), pl -> {
            bridge().cmd(pl, "whitelist", on ? "off" : "on");
            plugin.later(() -> openPlayers(pl), 10);
          });
      gui.set(11, Text.item(Material.PAPER, "<white><b>Whitelist anzeigen",
          count + " Spieler", "Klick auf einen Spieler entfernt ihn"), this::openWhitelist);
      gui.set(12, Text.item(Material.EMERALD, "<green><b>Spieler hinzufügen"), pl -> {
        pl.closeInventory();
        plugin.dialogs().prompt(pl, dialogs, "Spieler zur Whitelist", "Spielername",
            "/mc whitelist add ", n -> bridge().cmd(pl, "whitelist", "add", n));
      });
      gui.set(14, Text.item(Material.GOLDEN_HELMET, "<gold><b>Admins",
          "Anzeigen, hinzufügen, entfernen"), this::openAdmins);
      gui.set(16, Text.item(Material.NETHER_STAR, "<gold><b>OP vergeben",
          "In der Lobby oder auf einem Server"), pl -> {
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
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), back());
      gui.open(p);
    }));
  }

  private void openWhitelist(Player p) {
    bridge().request(p, "whitelist", null, wl -> {
      Gui gui = new Gui(6, "<dark_red>Whitelist");
      int slot = 0;
      for (Object o : Json.arr(wl.get("players"))) {
        String name = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.NAME_TAG, "<white>" + name, "<red>Klick: entfernen"),
            pl -> {
              bridge().cmd(pl, "whitelist", "remove", name);
              plugin.later(() -> openWhitelist(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openPlayers);
      gui.open(p);
    });
  }

  private void openAdmins(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "admins", null, data -> {
      boolean dialogs = Boolean.TRUE.equals(meta.get("dialogs"));
      Gui gui = new Gui(6, "<dark_red>Admins");
      int slot = 0;
      for (Object o : Json.arr(data.get("fixed"))) {
        gui.set(slot++, Text.item(Material.GOLDEN_HELMET, "<gold>" + o,
            "Aus .env (MCNET_ADMINS)", "Nur dort änderbar"), null);
      }
      for (Object o : Json.arr(data.get("extra"))) {
        String name = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.NAME_TAG, "<white>" + name, "<red>Klick: Admin entziehen"),
            pl -> {
              bridge().cmd(pl, "admins", "remove", name);
              plugin.later(() -> openAdmins(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openPlayers);
      gui.set(49, Text.item(Material.EMERALD, "<green><b>Admin hinzufügen"), pl -> {
        pl.closeInventory();
        plugin.dialogs().prompt(pl, dialogs, "Neuer Admin", "Spielername", "/mc admins add ",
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
    String time = t < 0 ? "normal" : t == 6000 ? "Mittag" : t == 12500 ? "Sonnenuntergang"
        : t == 18000 ? "Nacht" : t + " Ticks";
    Gui gui = new Gui(3, "<dark_red>Lobby");
    gui.set(10, Text.item(Material.RECOVERY_COMPASS, "<aqua><b>Spawn hier setzen",
        "Deine aktuelle Position und Blickrichtung"), pl -> {
          cfg.setSpawn(pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + "<green>Spawn gesetzt.");
          pl.closeInventory();
        });
    gui.set(11, Text.item(Material.CLOCK, "<aqua><b>Zeit: <white>" + time,
        "Klick: normal → Mittag → Sonnenuntergang → Nacht"), pl -> {
          long next = t < 0 ? 6000 : t == 6000 ? 12500 : t == 12500 ? 18000 : -1;
          cfg.setTimeLock(next);
          plugin.applyWorldLock();
          openLobby(pl);
        });
    gui.set(12, Text.item(Material.WATER_BUCKET, "<aqua><b>Immer klares Wetter: "
        + (cfg.clearWeather() ? "<green>AN" : "<red>AUS")), pl -> {
          cfg.setClearWeather(!cfg.clearWeather());
          plugin.applyWorldLock();
          openLobby(pl);
        });
    gui.set(14, Text.item(Material.OAK_SIGN, "<aqua><b>MOTD ändern",
        "Text in der Serverliste (MiniMessage)"), pl -> openSettings(pl));
    boolean building = plugin.isBuilder(p);
    gui.set(16, Text.item(Material.BRICKS, "<aqua><b>Baumodus: "
        + (building ? "<green>AN" : "<red>AUS"), "Kreativ, Schutz aus – nur für dich"), pl -> {
          plugin.toggleBuild(pl);
          openLobby(pl);
        });
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), back());
    gui.open(p);
  }

  // ---------------------------------------------------------------- Wartung

  void openMaintenance(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "moderation", null, data -> {
      Map<String, Object> mt = Json.obj(data.get("maintenance"));
      Map<String, Object> net = mt.get("network") == null ? null : Json.obj(mt.get("network"));
      Map<String, Object> servers = Json.obj(mt.get("servers"));
      Gui gui = new Gui(3, "<dark_red>Wartung");
      gui.set(11, Text.item(net == null ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
          "<white><b>Ganzes Netzwerk: " + (net == null ? "<green>offen" : "<red>Wartung"),
          net == null ? "Alle Spieler (außer Team) werden getrennt" : "Wartung " + Text.esc(MenuSupport.s(net, "untilText"))
              + (net.get("reason") == null ? "" : " – " + Text.esc(MenuSupport.s(net, "reason"))),
          "<aqua>Klick: " + (net == null ? "Wartung starten" : "Wartung beenden")), pl -> {
            pl.closeInventory();
            if (net == null) {
              plugin.dialogs().maintenanceOn(pl, MenuSupport.dialogs(meta), null);
            } else {
              bridge().cmd(pl, "maintenance", "off");
            }
          });
      gui.set(15, Text.item(Material.COMPARATOR, "<white><b>Einzelne Server",
          servers.isEmpty() ? "Gerade keiner in Wartung" : "In Wartung: " + Text.esc(String.join(", ", servers.keySet())),
          "<aqua>Klick: Server verwalten → Wartung"), serverMenus::openManage);
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), back());
      gui.open(p);
    }));
  }

  // ---------------------------------------------------------------- Live-Karten

  void openLiveMaps(Player p) {
    bridge().request(p, "servers", null, data -> {
      Gui gui = new Gui(6, "<dark_green>Live-Karten");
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
            "<white><b>" + name + "</b> " + (livemap ? "<green>AN" : "<red>AUS"),
            MenuSupport.typeLine(srv),
            livemap ? "Spieler öffnen sie mit /map" : "Wird beim Einschalten im Hintergrund gemalt",
            "",
            "<aqua>Klick: " + (livemap ? "ausschalten (Kacheln werden gelöscht)" : "einschalten")), pl -> {
              bridge().cmd(pl, "livemap", name, livemap ? "off" : "on");
              plugin.later(() -> openLiveMaps(pl), 10);
            });
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), back());
      if (!url.isEmpty()) {
        gui.set(49, Text.item(Material.COMPASS, "<aqua><b>Karte öffnen", on == 0 ? "Noch keine Karte eingeschaltet"
            : on + " Karte" + (on == 1 ? "" : "n") + " eingeschaltet", "<aqua>Klick: Link im Chat"), pl -> {
              pl.closeInventory();
              pl.sendRichMessage(Text.PREFIX + "<green>Live-Karte: <aqua><u><click:open_url:'" + url.replace("'", "")
                  + "'>" + Text.esc(url) + "</click></u>");
            });
      }
      gui.set(53, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openLiveMaps);
      gui.open(p);
    });
  }

  // ---------------------------------------------------------------- Einrichtungs-Assistent

  // ---------------------------------------------------------------- Moderation

  static final List<String> DURATIONS = List.of("30m", "1h", "6h", "1d", "3d", "7d", "30d", "dauerhaft");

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
