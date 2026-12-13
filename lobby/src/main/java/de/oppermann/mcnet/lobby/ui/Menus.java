package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyConfig;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.bridge.ProxyBridge;
import de.oppermann.mcnet.lobby.parkour.Parkour;
import de.oppermann.mcnet.lobby.world.LobbyObjects;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Alle Kisten-Menüs: Serverauswahl und Admin-Bereich. */
public final class Menus {

  private final LobbyPlugin plugin;

  public Menus(LobbyPlugin plugin) {
    this.plugin = plugin;
  }

  private ProxyBridge bridge() {
    return plugin.bridge();
  }

  private static Material statusMaterial(String status) {
    return switch (status) {
      case "running" -> Material.LIME_CONCRETE;
      case "starting" -> Material.YELLOW_CONCRETE;
      case "busy" -> Material.ORANGE_CONCRETE;
      default -> Material.GRAY_CONCRETE;
    };
  }

  private static String statusText(String status) {
    return switch (status) {
      case "running" -> "<green>läuft";
      case "starting" -> "<yellow>startet …";
      case "busy" -> "<gold>wird gestoppt …";
      default -> "<dark_gray>schläft – startet beim Beitreten";
    };
  }

  private static List<Map<String, Object>> servers(Map<String, Object> data) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object o : Json.arr(data.get("servers"))) {
      out.add(Json.obj(o));
    }
    return out;
  }

  private static String s(Map<String, Object> m, String key) {
    return String.valueOf(m.getOrDefault(key, ""));
  }

  /** "RAM 3,1/7,5 GB · CPU 40 %" oder leer. */
  private static String usageLine(Map<String, Object> srv) {
    if (!srv.containsKey("memMb")) {
      return "";
    }
    return String.format(java.util.Locale.GERMANY, "<gray>RAM <white>%.1f/%.1f GB</white> · CPU <white>%s %%</white>",
        ((Number) srv.get("memMb")).doubleValue() / 1024, ((Number) srv.get("limitMb")).doubleValue() / 1024,
        srv.get("cpu"));
  }

  /** Version zum Anzeigen – bei "LATEST" mit echter Version, z. B. "latest (1.21.4)". */
  private static String ver(Map<String, Object> srv) {
    String label = s(srv, "versionLabel");
    return label.isEmpty() ? s(srv, "version") : label;
  }

  /** "paper 1.21.4" bzw. "Modpack craftoria (neoforge 1.21.1)". */
  private static String typeLine(Map<String, Object> srv) {
    if (srv.containsKey("software")) {
      return "<yellow>Eigene Jar <gray>(" + Text.esc(s(srv, "software")) + " " + ver(srv) + ")";
    }
    if (srv.containsKey("experimental")) {
      return s(srv, "type") + " " + ver(srv) + " <gold>experimental";
    }
    if (srv.containsKey("modded") && !srv.containsKey("pack")) {
      return "<yellow>Mod-Server <gray>(" + s(srv, "loader") + " " + ver(srv) + ")";
    }
    if (srv.containsKey("pack")) {
      String pack = s(srv, "pack");
      int slash = pack.lastIndexOf('/');
      int colon = pack.indexOf(':');
      String shortName = slash >= 0 ? pack.substring(slash + 1) : colon >= 0 ? pack.substring(colon + 1) : pack;
      return "<yellow>Modpack " + Text.esc(shortName) + " <gray>(" + s(srv, "loader") + " "
          + ver(srv) + ")";
    }
    return s(srv, "type") + " " + ver(srv);
  }

  // ---------------------------------------------------------------- Serverauswahl (Kompass)

  public void openServers(Player p) {
    plugin.withMeta(p, meta -> openServers(p, meta));
  }

  private void openServers(Player p, Map<String, Object> meta) {
    bridge().request(p, "servers", null, data -> {
      List<Map<String, Object>> list = servers(data);
      Gui gui = new Gui(6, "<dark_aqua>Server <gray>(" + data.get("running") + "/"
          + data.get("maxRunning") + " laufen)");
      int slot = 0;
      for (Map<String, Object> srv : list) {
        String name = s(srv, "name");
        String status = s(srv, "status");
        boolean own = Boolean.TRUE.equals(srv.get("own"));
        if (own) {
          gui.shift(slot, pl -> openOwn(pl, name));
        }
        gui.set(slot++, Text.item(statusMaterial(status), "<white><b>" + name,
            typeLine(srv),
            statusText(status),
            "<gray>Spieler: <white>" + s(srv, "players"),
            srv.containsKey("direct") ? "<yellow>Direkt: <white>" + Text.esc(s(srv, "direct")) : "",
            srv.containsKey("directOnly") ? "<gray>Nur per Direktverbindung (Mehrspieler-Menü)" : "",
            srv.get("pregen") instanceof Map<?, ?> pg ? "<gold>Welt wird vorgeneriert: <white>"
                + Text.esc(String.valueOf(pg.get("text"))) : "",
            Boolean.TRUE.equals(srv.get("playerServer")) ? "<light_purple>Spieler-Server von " + Text.esc(s(srv, "owner"))
                + ("private".equals(s(srv, "access")) ? " · privat" : "") : "",
            maintLine(srv),
            "<aqua>Klick: beitreten",
            own ? "<gold>Shift-Klick: verwalten" : ""), pl -> {
              pl.closeInventory();
              bridge().cmd(pl, "join", name);
            });
      }
      if (Boolean.TRUE.equals(meta.get("creator"))) {
        Object quota = meta.getOrDefault("quota", 0);
        boolean free = quota instanceof Number n && n.intValue() > 0;
        gui.set(49, Text.item(free ? Material.EMERALD : Material.GRAY_DYE,
            free ? "<green><b>Eigener Server" : "<gray>Eigener Server",
            free ? "Bis " + s(meta, "playerRam") + " RAM · startet privat" : "Du hast schon deinen Server",
            free ? "Freunde einladen: /invite oder Shift-Klick" : "Shift-Klick auf ihn: verwalten"),
            free ? this::newServer : null);
      }
      if (list.isEmpty()) {
        gui.set(22, Text.item(Material.PAPER, "<gray>Noch keine Server",
            plugin.isAdmin(p) ? "Erstelle einen mit dem Smaragd unten." : "Frag einen Admin."), null);
      }
      if (plugin.isAdmin(p)) {
        gui.set(49, Text.item(Material.EMERALD, "<green><b>Neuer Server", "Server zusammenstellen"),
            this::newServer);
        gui.set(48, Text.item(Material.BOOKSHELF, "<green><b>Aus Vorlage", "Gespeicherte Vorlagen"),
            this::openTemplates);
      }
      gui.set(45, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openServers);
      if (!plugin.parkour().courses.isEmpty()) {
        gui.set(46, Text.item(Material.FEATHER, "<green><b>Parkour", "Strecken in der Lobby mit Zeitmessung"),
            this::openParkour);
      }
      gui.set(53, Text.item(Material.BARRIER, "<red>Schließen"), Player::closeInventory);
      gui.open(p);
    });
  }

  /** "⚠ Wartung bis 18:00 – Grund" oder leer. */
  private static String maintLine(Map<String, Object> srv) {
    if (srv.get("maintenance") == null) {
      return "";
    }
    Map<String, Object> m = Json.obj(srv.get("maintenance"));
    return "<red>⚠ Wartung " + Text.esc(s(m, "untilText")) + (m.get("reason") == null ? "" : " – " + Text.esc(s(m, "reason")));
  }

  void newServer(Player p) {
    p.closeInventory();
    plugin.withMeta(p, meta -> plugin.dialogs().createServer(p, meta));
  }

  /** Verwaltung des eigenen Spieler-Servers. */
  void openOwn(Player p, String name) {
    bridge().request(p, "servers", null, data -> {
      Map<String, Object> srv = null;
      for (Map<String, Object> x : servers(data)) {
        if (name.equals(s(x, "name"))) {
          srv = x;
        }
      }
      if (srv == null) {
        p.sendRichMessage(Text.PREFIX + "<red>Server nicht gefunden.");
        return;
      }
      boolean running = "running".equals(s(srv, "status"));
      boolean priv = "private".equals(s(srv, "access"));
      Gui gui = new Gui(3, "<dark_purple>Dein Server: " + name);
      gui.set(10, running
          ? Text.item(Material.RED_CONCRETE, "<red>Stoppen")
          : Text.item(Material.LIME_CONCRETE, "<green>Starten & beitreten"), pl -> {
            pl.closeInventory();
            bridge().cmd(pl, running ? "stop" : "join", name);
          });
      gui.set(11, Text.item(Material.REPEATER, "<yellow>Neu starten", "Mit 30 s Countdown"), pl -> {
        pl.closeInventory();
        bridge().cmd(pl, "restart", name, "30");
      });
      Object members = srv.get("members");
      gui.set(13, Text.item(Material.PLAYER_HEAD, "<aqua>Freunde einladen",
          "Eingeladen: <white>" + (members == null || Json.arr(members).isEmpty() ? "niemand"
              : Text.esc(String.join(", ", Json.arr(members).stream().map(String::valueOf).toList()))),
          "Eingeladene dürfen auch ohne Whitelist ins Netzwerk"), pl -> {
            pl.closeInventory();
            plugin.withMeta(pl, meta -> plugin.dialogs().invite(pl, dialogs(meta), name));
          });
      gui.set(14, Text.item(Material.TRIPWIRE_HOOK, priv ? "<white>Privat <gray>– nur Eingeladene" : "<white>Offen <gray>– für alle",
          "<aqua>Klick: " + (priv ? "für alle öffnen" : "privat machen")), pl -> {
            bridge().cmd(pl, "access", name, priv ? "open" : "private");
            plugin.later(() -> openOwn(pl, name), 10);
          });
      gui.set(15, Text.item(Material.DIAMOND, "<aqua>Mich zum OP machen", running ? "" : "<red>Server muss laufen"), pl -> {
        pl.closeInventory();
        bridge().cmd(pl, "op", name, pl.getName());
      });
      gui.set(16, Text.item(Material.TNT, "<red>Server löschen", "Welt und alles – endgültig"), pl -> {
        Gui c = new Gui(3, "<dark_red>" + name + " wirklich löschen?");
        c.set(11, Text.item(Material.RED_CONCRETE, "<red><b>Ja, endgültig löschen"), x -> {
          x.closeInventory();
          bridge().cmd(x, "delete", name, "confirm");
        });
        c.set(15, Text.item(Material.LIME_CONCRETE, "<green>Nein, behalten"), x -> openOwn(x, name));
        c.open(pl);
      });
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openServers);
      gui.open(p);
    });
  }

  // ---------------------------------------------------------------- Admin-Hauptmenü

  public void openAdmin(Player p) {
    plugin.withMeta(p, meta -> {
      if (!Boolean.TRUE.equals(meta.get("admin"))) {
        if (Boolean.TRUE.equals(meta.get("staff"))) {
          openModeration(p);
        } else {
          p.sendRichMessage(Text.PREFIX + "<red>Nur für Admins.");
        }
        return;
      }
      Gui gui = new Gui(3, "<dark_red>Admin");
      gui.set(2, Text.item(Material.SHIELD, "<gold><b>Moderation",
          "Spieler bestrafen, Reports, aktive Strafen"), this::openModeration);
      gui.set(6, Text.item(Material.FEATHER, "<green><b>Parkour",
          "Strecken anlegen: Start, Checkpoints, Ziel"), this::openParkourAdmin);
      gui.set(20, Text.item(Material.IRON_PICKAXE, "<yellow><b>Wartung",
          "Netzwerk oder einzelne Server sperren"), this::openMaintenance);
      gui.set(24, Text.item(Material.FILLED_MAP, "<green><b>Live-Karten",
          "Karte pro Server ein- und ausschalten"), this::openLiveMaps);
      gui.set(10, Text.item(Material.COMPARATOR, "<aqua><b>Server verwalten",
          "Starten, stoppen, Logs, löschen"), this::openManage);
      gui.set(12, Text.item(Material.REDSTONE, "<aqua><b>Netzwerk-Limits",
          "Max. Server, RAM, Idle-Zeit, MOTD"), this::openSettings);
      gui.set(14, Text.item(Material.PLAYER_HEAD, "<aqua><b>Spieler & Rechte",
          "Whitelist, Admins, OP"), this::openPlayers);
      gui.set(16, Text.item(Material.SUNFLOWER, "<aqua><b>Lobby",
          "Spawn, Zeit, Wetter, Baumodus"), this::openLobby);
      gui.set(4, Text.item(Material.END_PORTAL_FRAME, "<aqua><b>Portale, NPCs & Orte",
          "Wegweiser zu den Servern bauen"), this::openObjects);
      gui.set(18, Text.item(Material.WRITABLE_BOOK, "<green><b>Einrichtung",
          "Schritt für Schritt: Server, Regeln, Lobby, Extras"), this::openSetup);
      gui.set(22, Text.item(Material.BARRIER, "<red>Schließen"), Player::closeInventory);
      gui.open(p);
    });
  }

  private Gui.Action back() {
    return this::openAdmin;
  }

  // ---------------------------------------------------------------- Server verwalten

  void openManage(Player p) {
    bridge().request(p, "servers", null, data -> {
      String host = data.containsKey("hostFreeMb") ? String.format(java.util.Locale.GERMANY,
          " <gray>(%.1f GB RAM frei)", ((Number) data.get("hostFreeMb")).doubleValue() / 1024) : "";
      Gui gui = new Gui(6, "<dark_red>Server verwalten" + host);
      int slot = 0;
      for (Map<String, Object> srv : servers(data)) {
        String name = s(srv, "name");
        String status = s(srv, "status");
        gui.set(slot++, Text.item(statusMaterial(status), "<white><b>" + name,
            typeLine(srv) + " <gray>· " + s(srv, "ram"),
            statusText(status),
            usageLine(srv),
            "<gray>Erstellt von: <white>" + Text.esc(s(srv, "owner")),
            "",
            "<aqua>Klick: verwalten"), pl -> openServer(pl, srv));
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), back());
      gui.set(49, Text.item(Material.EMERALD, "<green><b>Neuer Server"), this::newServer);
      gui.set(50, Text.item(Material.BOOKSHELF, "<green><b>Vorlagen"), this::openTemplates);
      gui.set(53, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openManage);
      gui.open(p);
    });
  }

  private void openServer(Player p, Map<String, Object> srv) {
    String name = s(srv, "name");
    boolean running = "running".equals(s(srv, "status"));
    Gui gui = new Gui(4, "<dark_red>" + name);
    boolean always = Boolean.TRUE.equals(srv.get("alwaysOn"));
    gui.set(19, Text.item(Material.BEACON, "<white>Immer an: " + (always ? "<green>AN" : "<red>AUS"),
        "Kein Schlafmodus, startet automatisch"), pl -> {
          bridge().cmd(pl, "always", name, always ? "off" : "on");
          plugin.later(() -> openManage(pl), 10);
        });
    gui.set(20, Text.item(Material.REPEATER, "<yellow>Neu starten", "Mit 30 s Countdown im Chat",
        running ? "" : "<red>läuft gerade nicht"), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "restart", name, "30");
        });
    gui.set(21, Text.item(Material.CHEST, "<aqua>Plugins / Mods", "Installieren und entfernen"),
        pl -> openPlugins(pl, name));
    gui.set(23, Text.item(Material.SLIME_BALL, "<aqua>Klonen", "Kopie samt Welt (Server gestoppt)"),
        pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().cloneServer(pl, dialogs(meta), name));
        });
    gui.set(24, Text.item(Material.BOOKSHELF, "<aqua>Als Vorlage speichern"), pl -> {
      pl.closeInventory();
      plugin.withMeta(pl, meta -> plugin.dialogs().saveTemplate(pl, dialogs(meta), name));
    });
    gui.set(25, Text.item(Material.TNT, "<red>Welt zurücksetzen",
        Boolean.TRUE.equals(srv.get("hasMap")) ? "Map wird neu eingesetzt" : "Neue Welt wird erzeugt",
        "Server muss gestoppt sein"), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "reset", name);
        });
    gui.set(26, Text.item(Material.FILLED_MAP, "<aqua>Neue Map", "Link zu einer Map-Zip",
        "Server muss gestoppt sein"), pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().newMap(pl, dialogs(meta), name));
        });
    gui.set(4, Text.item(statusMaterial(s(srv, "status")), "<white><b>" + name,
        s(srv, "type") + " " + ver(srv) + " · " + s(srv, "ram"),
        statusText(s(srv, "status"))), null);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Beitreten"), pl -> {
      pl.closeInventory();
      bridge().cmd(pl, "join", name);
    });
    gui.set(11, Text.item(Material.LIME_DYE, "<green>Starten"), pl -> {
      pl.closeInventory();
      bridge().cmd(pl, "start", name);
    });
    gui.set(12, Text.item(Material.GRAY_DYE, "<gray>Stoppen", "Spieler kommen in die Lobby,",
        "die Welt bleibt erhalten"), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "stop", name);
        });
    boolean chatOn = !Boolean.FALSE.equals(srv.get("chat"));
    gui.set(13, Text.item(chatOn ? Material.LIME_DYE : Material.GRAY_DYE,
        "<white>Netzwerk-Chat: " + (chatOn ? "<green>AN" : "<red>AUS"),
        "Klick zum " + (chatOn ? "Abtrennen" : "Verbinden")), pl -> {
          bridge().cmd(pl, "chat", chatOn ? "off" : "on", name);
          plugin.later(() -> openManage(pl), 10);
        });
    gui.set(14, Text.item(Material.BOOK, "<yellow>Logs", "Letzte 20 Zeilen im Chat"), pl -> {
      pl.closeInventory();
      bridge().cmd(pl, "logs", name, "20");
    });
    gui.set(15, Text.item(Material.NETHER_STAR, "<gold>OP vergeben", "Server muss laufen"),
        pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), "OP auf " + name, "Spielername",
              "/mc op " + name + " ", n -> bridge().cmd(pl, "op", name, n)));
        });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen", "Server samt Welt – endgültig!"),
        pl -> confirmDelete(pl, name));
    boolean livemap = Boolean.TRUE.equals(srv.get("livemap"));
    gui.set(29, Text.item(Material.FILLED_MAP, "<white>Live-Karte: " + (livemap ? "<green>AN" : "<red>AUS"),
        livemap ? "Spieler finden sie mit /map" : "Draufsicht mit Spielern im Browser",
        "<aqua>Klick: " + (livemap ? "ausschalten" : "einschalten")), pl -> {
          bridge().cmd(pl, "livemap", name, livemap ? "off" : "on");
          plugin.later(() -> openManage(pl), 10);
        });
    boolean maint = srv.get("maintenance") != null;
    gui.set(28, Text.item(Material.IRON_PICKAXE, "<white>Wartung: " + (maint ? "<red>AN" : "<green>AUS"),
        maint ? maintLine(srv) : "Nur Admins und Moderatoren kommen rein",
        "<aqua>Klick: " + (maint ? "beenden" : "einschalten")), pl -> {
          pl.closeInventory();
          if (maint) {
            bridge().cmd(pl, "maintenance", name, "off");
          } else {
            plugin.withMeta(pl, meta -> plugin.dialogs().maintenanceOn(pl, dialogs(meta), name));
          }
        });
    gui.set(31, Text.item(Material.ARROW, "<gray>Zurück"), this::openManage);
    gui.open(p);
  }

  private static boolean dialogs(Map<String, Object> meta) {
    return Boolean.TRUE.equals(meta.get("dialogs"));
  }

  // ---------------------------------------------------------------- Plugins / Mods

  void openPlugins(Player p, String server) {
    bridge().request(p, "plugins", Map.of("server", server), data -> {
      String kind = s(data, "kind");
      Gui gui = new Gui(6, "<dark_red>" + kind + " · " + server);
      int slot = 0;
      for (Object o : Json.arr(data.get("files"))) {
        String f = String.valueOf(o);
        if (slot >= 45) {
          break;
        }
        gui.set(slot++, Text.item(Material.PAPER, "<white>" + Text.esc(f), "<red>Klick: entfernen"), pl -> {
          bridge().cmd(pl, "plugins", server, "remove", f);
          plugin.later(() -> openPlugins(pl, server), 10);
        });
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openManage);
      gui.set(49, Text.item(Material.SPYGLASS, "<green><b>Auf Modrinth suchen"), pl -> {
        pl.closeInventory();
        plugin.withMeta(pl, meta -> plugin.dialogs().pluginSearch(pl, dialogs(meta), server,
            q -> openSearch(pl, server, q)));
      });
      if (Boolean.TRUE.equals(data.get("running"))) {
        gui.set(53, Text.item(Material.REPEATER, "<yellow>Neu starten", "Damit Änderungen wirken"), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "restart", server, "30");
        });
      }
      gui.open(p);
    });
  }

  private void openSearch(Player p, String server, String query) {
    p.sendRichMessage(Text.PREFIX + "<gray>Suche „" + Text.esc(query) + "“ …");
    bridge().request(p, "pluginsearch", Map.of("server", server, "query", query), data -> {
      Gui gui = new Gui(3, "<dark_red>Modrinth: " + Text.esc(query.length() > 20 ? query.substring(0, 20) : query));
      int slot = 0;
      for (Object o : Json.arr(data.get("hits"))) {
        Map<String, Object> h = Json.obj(o);
        String slug = s(h, "slug");
        long dl = h.get("downloads") instanceof Number n ? n.longValue() : 0;
        gui.set(slot++, Text.item(Material.ENCHANTED_BOOK, "<white>" + Text.esc(s(h, "title")),
            Text.esc(s(h, "description")), "<dark_gray>" + dl / 1000 + "k Downloads", "",
            "<green>Klick: installieren"), pl -> {
              bridge().cmd(pl, "plugins", server, "add", slug);
              plugin.later(() -> openPlugins(pl, server), 40);
            });
        if (slot >= 18) {
          break;
        }
      }
      if (slot == 0) {
        gui.set(13, Text.item(Material.BARRIER, "<red>Nichts gefunden", "für diese Version/diesen Loader"), null);
      }
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), pl -> openPlugins(pl, server));
      gui.open(p);
    });
  }

  // ---------------------------------------------------------------- Vorlagen

  void openTemplates(Player p) {
    bridge().request(p, "templates", null, data -> {
      Gui gui = new Gui(6, "<dark_red>Vorlagen");
      int slot = 0;
      for (Object o : Json.arr(data.get("templates"))) {
        Map<String, Object> t = Json.obj(o);
        String name = s(t, "name");
        String extra = Boolean.TRUE.equals(t.get("world")) ? "mit Welt"
            : Boolean.TRUE.equals(t.get("files")) ? "mit Plugins/Configs" : "nur Einstellungen";
        if (slot >= 45) {
          break;
        }
        gui.shift(slot, pl -> {
          bridge().cmd(pl, "template", "delete", name);
          plugin.later(() -> openTemplates(pl), 10);
        });
        gui.set(slot++, Text.item(Material.KNOWLEDGE_BOOK, "<white><b>" + name,
            s(t, "type") + " " + s(t, "version") + (s(t, "ram").isEmpty() ? "" : " · " + s(t, "ram")),
            extra + (Boolean.TRUE.equals(t.get("map")) ? " · Map" : ""), "",
            "<green>Klick: Server daraus erstellen", "<red>Shift-Klick: löschen"), pl -> {
              pl.closeInventory();
              plugin.withMeta(pl, meta -> plugin.dialogs().fromTemplate(pl, dialogs(meta), name));
            });
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.PAPER, "<gray>Noch keine Vorlagen",
            "Server verwalten → Server → Als Vorlage speichern"), null);
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openManage);
      gui.open(p);
    });
  }

  private void confirmDelete(Player p, String name) {
    Gui gui = new Gui(3, "<dark_red>" + name + " wirklich löschen?");
    gui.set(11, Text.item(Material.RED_CONCRETE, "<red><b>Ja, endgültig löschen",
        "Welt und Einstellungen sind weg"), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "delete", name, "confirm");
        });
    gui.set(15, Text.item(Material.LIME_CONCRETE, "<green>Nein, behalten"), this::openManage);
    gui.open(p);
  }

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
              for (Map<String, Object> srv : servers(data)) {
                if ("running".equals(s(srv, "status"))) {
                  names.add(s(srv, "name"));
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

  /** Holt die Serverliste (für die Zielauswahl) und ruft dann then mit den Zielen auf. */
  private void withTargets(Player p, java.util.function.BiConsumer<Boolean, List<String>> then) {
    plugin.withMeta(p, meta -> bridge().request(p, "servers", null, data -> {
      plugin.objects().updateStatus(data);
      then.accept(Boolean.TRUE.equals(meta.get("dialogs")), plugin.objects().targetIds());
    }));
  }

  void openObjects(Player p) {
    WorldObjects o = plugin.objects();
    Gui gui = new Gui(6, "<dark_red>Portale, NPCs & Orte");
    int slot = 0;
    for (LobbyObjects.Npc n : o.data.npcs.values()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.PLAYER_HEAD, "<white><b>NPC " + n.id,
          "Ziel: <white>" + n.target.id(), "Skin: <white>" + Text.esc(n.skin), "",
          "<aqua>Klick: bearbeiten"), pl -> openNpc(pl, n.id));
    }
    for (LobbyObjects.Portal po : o.data.portals.values()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.END_PORTAL_FRAME, "<white><b>Portal " + po.id,
          "Ziel: <white>" + po.target.id(), "", "<aqua>Klick: bearbeiten"),
          pl -> openPortal(pl, po.id));
    }
    for (String b : o.data.boards.keySet()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.GOLD_BLOCK, "<white><b>Bestenliste " + b,
          "Hologramm mit der Spielzeit-Rangliste", "", "<red>Klick: entfernen"), pl -> {
            o.data.boards.remove(b);
            o.data.save();
            o.rebuild();
            openObjects(pl);
          });
    }
    for (String w : o.data.warps.keySet()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.LODESTONE, "<white><b>Ort " + w,
          "Ziel für Portale/NPCs: <white>warp:" + w, "Spieler: <white>/warp " + w, "",
          "<aqua>Klick: bearbeiten"), pl -> openWarp(pl, w));
    }
    gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), back());
    gui.set(46, Text.item(Material.GOLD_BLOCK, "<green><b>Bestenliste hier aufstellen",
        "Hologramm: wer am meisten gespielt hat"), pl -> {
          String id = o.data.newId("b");
          o.data.boards.put(id, LobbyObjects.Loc.of(pl.getLocation().clone().add(0, 2.2, 0)));
          o.data.save();
          o.rebuild();
          pl.sendRichMessage(Text.PREFIX + "<green>Bestenliste aufgestellt.");
          openObjects(pl);
        });
    gui.set(47, Text.item(Material.ARMOR_STAND, "<green><b>NPC hier erstellen",
        "An deiner Position, mit deiner Blickrichtung"), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(48, Text.item(Material.CYAN_DYE, "<aqua>Portal: Ecke 1 hier",
        plugin.selectionInfo(p, 1)), pl -> {
          plugin.objectsCommand(pl, new String[] {"portal", "pos1"});
          openObjects(pl);
        });
    gui.set(49, Text.item(Material.MAGENTA_DYE, "<aqua>Portal: Ecke 2 hier",
        plugin.selectionInfo(p, 2)), pl -> {
          plugin.objectsCommand(pl, new String[] {"portal", "pos2"});
          openObjects(pl);
        });
    gui.set(50, Text.item(Material.END_PORTAL_FRAME, "<green><b>Portal erstellen",
        "Aus Ecke 1 und Ecke 2 (Blöcke, in die man läuft)"), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> plugin.dialogs().createPortal(pl, dialogs, targets));
        });
    gui.set(51, Text.item(Material.LODESTONE, "<green><b>Ort hier speichern",
        "z. B. Parkour-Start – Ziel für Portale/NPCs und /warp"), pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), "Ort speichern", "Name (a-z, 0-9, -)",
              "/warp set ", name -> plugin.objectsCommand(pl, new String[] {"warp", "set", name})));
        });
    gui.open(p);
  }

  private void openNpc(Player p, String id) {
    WorldObjects o = plugin.objects();
    LobbyObjects.Npc n = o.data.npcs.get(id);
    if (n == null) {
      openObjects(p);
      return;
    }
    Gui gui = new Gui(3, "<dark_red>NPC " + id);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Hinteleportieren"), pl -> {
      Location l = n.loc.toLocation();
      if (l != null) {
        pl.teleport(l);
      }
      pl.closeInventory();
    });
    gui.set(11, Text.item(Material.ARMOR_STAND, "<aqua>Hierher verschieben",
        "Deine Position und Blickrichtung"), pl -> {
          o.moveNpc(id, pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + "<green>NPC verschoben.");
          pl.closeInventory();
        });
    gui.set(12, Text.item(Material.COMPASS, "<aqua>Ziel ändern", "Aktuell: <white>" + n.target.id()),
        pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) ->
              plugin.dialogs().changeTarget(pl, dialogs, targets, id, n.target.id()));
        });
    gui.set(14, Text.item(Material.PLAYER_HEAD, "<aqua>Skin ändern", "Aktuell: <white>" + Text.esc(n.skin)),
        pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), "Skin ändern", "Minecraft-Name",
              "/npc skin ", skin -> {
                if (skin.matches("[A-Za-z0-9_]{1,16}")) {
                  o.setNpcSkin(id, skin);
                  pl.sendRichMessage(Text.PREFIX + "<green>Skin geändert.");
                } else {
                  pl.sendRichMessage(Text.PREFIX + "<red>Ungültiger Name.");
                }
              }));
        });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen"), pl -> {
      o.remove(id);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openObjects);
    gui.open(p);
  }

  private void openPortal(Player p, String id) {
    WorldObjects o = plugin.objects();
    LobbyObjects.Portal po = o.data.portals.get(id);
    if (po == null) {
      openObjects(p);
      return;
    }
    Gui gui = new Gui(3, "<dark_red>Portal " + id);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Hinteleportieren"), pl -> {
      Location top = po.top();
      if (top != null) {
        pl.teleport(top);
      }
      pl.closeInventory();
    });
    gui.set(12, Text.item(Material.COMPASS, "<aqua>Ziel ändern", "Aktuell: <white>" + po.target.id()),
        pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) ->
              plugin.dialogs().changeTarget(pl, dialogs, targets, id, po.target.id()));
        });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen"), pl -> {
      o.remove(id);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openObjects);
    gui.open(p);
  }

  private void openWarp(Player p, String name) {
    WorldObjects o = plugin.objects();
    Gui gui = new Gui(3, "<dark_red>Ort " + name);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Hinteleportieren"), pl -> {
      plugin.objectsCommand(pl, new String[] {"warp", name});
      pl.closeInventory();
    });
    gui.set(12, Text.item(Material.LODESTONE, "<aqua>Hierher verschieben"), pl -> {
      o.setWarp(name, pl.getLocation());
      pl.sendRichMessage(Text.PREFIX + "<green>Ort verschoben.");
      pl.closeInventory();
    });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen"), pl -> {
      o.remove(name);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openObjects);
    gui.open(p);
  }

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
          net == null ? "Alle Spieler (außer Team) werden getrennt" : "Wartung " + Text.esc(s(net, "untilText"))
              + (net.get("reason") == null ? "" : " – " + Text.esc(s(net, "reason"))),
          "<aqua>Klick: " + (net == null ? "Wartung starten" : "Wartung beenden")), pl -> {
            pl.closeInventory();
            if (net == null) {
              plugin.dialogs().maintenanceOn(pl, dialogs(meta), null);
            } else {
              bridge().cmd(pl, "maintenance", "off");
            }
          });
      gui.set(15, Text.item(Material.COMPARATOR, "<white><b>Einzelne Server",
          servers.isEmpty() ? "Gerade keiner in Wartung" : "In Wartung: " + Text.esc(String.join(", ", servers.keySet())),
          "<aqua>Klick: Server verwalten → Wartung"), this::openManage);
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), back());
      gui.open(p);
    }));
  }

  // ---------------------------------------------------------------- Live-Karten

  void openLiveMaps(Player p) {
    bridge().request(p, "servers", null, data -> {
      Gui gui = new Gui(6, "<dark_green>Live-Karten");
      String url = s(data, "mapUrl");
      int slot = 0;
      int on = 0;
      for (Map<String, Object> srv : servers(data)) {
        if (slot >= 45) {
          break;
        }
        String name = s(srv, "name");
        boolean livemap = Boolean.TRUE.equals(srv.get("livemap"));
        on += livemap ? 1 : 0;
        gui.set(slot++, Text.item(livemap ? Material.FILLED_MAP : Material.GRAY_DYE,
            "<white><b>" + name + "</b> " + (livemap ? "<green>AN" : "<red>AUS"),
            typeLine(srv),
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

  private static boolean stepDone(Map<String, Object> data, String id) {
    for (Object o : (List<?>) data.getOrDefault("steps", List.of())) {
      if (o instanceof Map<?, ?> m && id.equals(m.get("id"))) {
        return Boolean.TRUE.equals(m.get("done"));
      }
    }
    return false;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> extra(Map<String, Object> data, String key) {
    Object e = data.get("extras") instanceof Map<?, ?> m ? m.get(key) : null;
    return e instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
  }

  private void setupOp(Player p, String op, String step, Runnable then) {
    Map<String, Object> params = new java.util.LinkedHashMap<>();
    params.put("op", op);
    if (step != null) {
      params.put("step", step);
    }
    bridge().request(p, "setup", params, d -> then.run());
  }

  /** Übersicht: vier Schritte mit Haken. */
  public void openSetup(Player p) {
    bridge().request(p, "setup", null, data -> {
      int done = ((Number) data.getOrDefault("done", 0)).intValue();
      int total = ((Number) data.getOrDefault("total", 4)).intValue();
      Gui gui = new Gui(3, "<dark_green>Einrichtung " + done + "/" + total);
      gui.set(4, Text.item(done == total ? Material.NETHER_STAR : Material.WRITABLE_BOOK,
          "<gold><b>Willkommen bei mcnet!",
          done == total ? "<green>Alles eingerichtet – viel Spaß!" : "Vier kurze Schritte, jederzeit unterbrechbar.",
          "Den gleichen Stand gibt es im Dashboard unter <white>Einrichtung</white>."), null);
      String[][] steps = {
          {"server", "1", "Ersten Server anlegen", "Typ, Version, RAM – danach direkt hin"},
          {"rules", "2", "Regeln & Grenzen", "Whitelist, Admins, wer Server anlegen darf, RAM, Schlafmodus"},
          {"lobby", "3", "Lobby gestalten", "Spawn, NPCs/Portale zu deinen Servern, Serverlisten-Text"},
          {"extras", "4", "Extras verbinden", "Dashboard, Discord, Bedrock, Live-Karte"}};
      Material[] icons = {Material.GRASS_BLOCK, Material.COMPARATOR, Material.SUNFLOWER, Material.ENDER_EYE};
      int[] slots = {10, 12, 14, 16};
      for (int i = 0; i < steps.length; i++) {
        String[] st = steps[i];
        boolean ok = stepDone(data, st[0]);
        gui.set(slots[i], Text.item(ok ? Material.LIME_DYE : icons[i],
            (ok ? "<green>✔ " : "<yellow>" + st[1] + ". ") + "<b>" + st[2], st[3], "",
            ok ? "<gray>Erledigt – Klick: nochmal ansehen" : "<aqua>Klick: los geht's"), pl -> {
              switch (st[0]) {
                case "server" -> setupServer(pl, data);
                case "rules" -> openSetupRules(pl);
                case "lobby" -> openSetupLobby(pl);
                default -> openSetupExtras(pl);
              }
            });
      }
      gui.set(22, Text.item(Material.BARRIER, "<gray>Später", "Weiter mit <white>/mc setup"), Player::closeInventory);
      gui.set(26, Text.item(Material.GRAY_DYE, "<gray>Nicht mehr anzeigen",
          "Zurückholen mit <white>/mc setup show"), pl -> setupOp(pl, "dismiss", null, () -> {
            pl.closeInventory();
            pl.sendRichMessage(Text.PREFIX + "<gray>Einrichtung ausgeblendet. Zurück mit <white>/mc setup show</white>.");
          }));
      gui.open(p);
    });
  }

  private void setupServer(Player p, Map<String, Object> data) {
    List<?> servers = (List<?>) data.getOrDefault("servers", List.of());
    if (servers.isEmpty()) {
      p.closeInventory();
      p.sendRichMessage(Text.PREFIX + "<gray>Tipp: <white>paper</white> + <white>latest</white> ist ein guter Start. "
          + "Nach dem Erstellen findest du den Server im Kompass.");
      plugin.withMeta(p, meta -> plugin.dialogs().createServer(p, meta));
      return;
    }
    Gui gui = new Gui(3, "<dark_green>1. Erster Server");
    gui.set(11, Text.item(Material.LIME_DYE, "<green>✔ <b>Du hast schon Server",
        servers.stream().map(String::valueOf).limit(6).map(n -> "<white>" + n).toArray(String[]::new)), null);
    gui.set(13, Text.item(Material.GRASS_BLOCK, "<aqua><b>Weiteren Server anlegen"), pl -> {
      pl.closeInventory();
      plugin.withMeta(pl, meta -> plugin.dialogs().createServer(pl, meta));
    });
    gui.set(15, Text.item(Material.COMPASS, "<aqua><b>Server ansehen", "Starten, beitreten, verwalten"), this::openServers);
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
    gui.open(p);
  }

  @SuppressWarnings("unchecked")
  private void openSetupRules(Player p) {
    plugin.withMeta(p, meta -> bridge().request(p, "setup", null, data -> {
      Map<String, Object> r = data.get("rules") instanceof Map<?, ?> m ? (Map<String, Object>) (Map<?, ?>) m : Map.of();
      boolean wl = Boolean.TRUE.equals(r.get("whitelist"));
      Gui gui = new Gui(3, "<dark_green>2. Regeln & Grenzen");
      gui.set(10, Text.item(wl ? Material.IRON_DOOR : Material.OAK_DOOR,
          "<aqua><b>Whitelist: " + (wl ? "<green>AN" : "<red>AUS"),
          wl ? "Nur eingetragene Spieler kommen rein" : "Jeder mit der Adresse kann joinen",
          "", "<aqua>Klick: umschalten"), pl -> {
            bridge().cmd(pl, "whitelist", wl ? "off" : "on");
            plugin.later(() -> openSetupRules(pl), 10);
          });
      gui.set(11, Text.item(Material.PLAYER_HEAD, "<aqua><b>Spieler & Admins",
          "Whitelist-Einträge, weitere Admins, OP"), this::openPlayers);
      gui.set(12, Text.item(Material.EMERALD, "<aqua><b>Eigene Server für Spieler",
          "Freigeschaltet: <white>" + s(r, "creators"),
          "Je Spieler: <white>" + s(r, "playerServers") + " Server à " + s(r, "playerRam"),
          "", "<aqua>Klick: Spieler freischalten"), pl -> {
            pl.closeInventory();
            plugin.dialogs().prompt(pl, dialogs(meta), "Spieler freischalten",
                "Spielername – darf dann eigene Server anlegen", "/mc creators add ",
                name -> bridge().cmd(pl, "creators", "add", name));
          });
      gui.set(14, Text.item(Material.REDSTONE, "<aqua><b>Grenzen & Schlafmodus",
          "Gleichzeitig: <white>" + s(r, "maxrunning") + "</white> · RAM: <white>" + s(r, "defaultram")
              + "</white> (max. <white>" + s(r, "maxram") + "</white>)",
          "Schlafen nach <white>" + s(r, "idle") + " min</white> ohne Spieler",
          "", "<aqua>Klick: ändern"), this::openSettings);
      gui.set(16, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
          pl -> setupOp(pl, "done", "rules", () -> openSetup(pl)));
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
      gui.open(p);
    }));
  }

  private void openSetupLobby(Player p) {
    LobbyConfig cfg = plugin.config();
    Gui gui = new Gui(3, "<dark_green>3. Lobby gestalten");
    gui.set(10, Text.item(Material.RECOVERY_COMPASS, "<aqua><b>Spawn hier setzen",
        "Hier landen alle beim Betreten der Lobby"), pl -> {
          cfg.setSpawn(pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + "<green>Spawn gesetzt.");
        });
    gui.set(11, Text.item(Material.ARMOR_STAND, "<aqua><b>NPC hier aufstellen",
        "Rechtsklick auf den NPC bringt Spieler zum Server"), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(12, Text.item(Material.END_PORTAL_FRAME, "<aqua><b>Portale, NPCs & Orte",
        "Portal bauen: Ecke 1, Ecke 2, erstellen"), this::openObjects);
    boolean building = plugin.isBuilder(p);
    gui.set(14, Text.item(Material.BRICKS, "<aqua><b>Baumodus: " + (building ? "<green>AN" : "<red>AUS"),
        "Kreativ und Schutz aus – nur für dich, zum Umbauen"), pl -> {
          plugin.toggleBuild(pl);
          openSetupLobby(pl);
        });
    gui.set(15, Text.item(Material.OAK_SIGN, "<aqua><b>Text in der Serverliste",
        "MOTD und weitere Einstellungen"), this::openSettings);
    gui.set(16, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
        pl -> setupOp(pl, "done", "lobby", () -> openSetup(pl)));
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
    gui.open(p);
  }

  private void openSetupExtras(Player p) {
    bridge().request(p, "setup", null, data -> {
      Map<String, Object> dash = extra(data, "dashboard");
      boolean dashOk = Boolean.TRUE.equals(dash.get("ok"));
      boolean discordOk = Boolean.TRUE.equals(extra(data, "discord").get("ok"));
      boolean bedrockOk = Boolean.TRUE.equals(extra(data, "bedrock").get("ok"));
      boolean mapOk = Boolean.TRUE.equals(extra(data, "map").get("ok"));
      Gui gui = new Gui(3, "<dark_green>4. Extras");
      gui.set(10, Text.item(dashOk ? Material.LIME_DYE : Material.PAPER,
          (dashOk ? "<green>✔ " : "<yellow>") + "<b>Web-Dashboard",
          dashOk ? "Klick: Code für dein Konto holen" : "Auf dem Server einmal ausführen:",
          dashOk ? "" : "<white>sudo mcnet dashboard"), pl -> {
            pl.closeInventory();
            if (dashOk) {
              bridge().cmd(pl, "web");
            } else {
              pl.sendRichMessage(Text.PREFIX + "<gray>Dashboard einrichten: auf dem Server <white>sudo mcnet dashboard</white>, "
                  + "danach hier <white>/mc web</white> für dein Konto.");
            }
          });
      gui.set(12, Text.item(discordOk ? Material.LIME_DYE : Material.BELL,
          (discordOk ? "<green>✔ " : "<yellow>") + "<b>Discord",
          discordOk ? "Bot ist verbunden" : "Chat-Brücke, Meldungen, Befehle", "", "<aqua>Klick: Anleitung"), pl -> {
            pl.closeInventory();
            pl.sendRichMessage(Text.PREFIX + "<gray>Discord-Bot: <aqua><u><click:open_url:'"
                + "https://github.com/FlorianOppermann/mcnet/blob/main/README.de.md#discord'>Anleitung öffnen</click></u></aqua>"
                + " · Token kommt in <white>discord.properties</white>, dann <white>/mc discord reload</white>.");
          });
      gui.set(14, Text.item(bedrockOk ? Material.LIME_DYE : Material.PRISMARINE_SHARD,
          (bedrockOk ? "<green>✔ " : "<yellow>") + "<b>Bedrock-Crossplay",
          bedrockOk ? "Geyser ist installiert" : "Handy/Konsole spielen mit – auf dem Server:",
          bedrockOk ? "" : "<white>sudo mcnet bedrock"), null);
      gui.set(16, Text.item(mapOk ? Material.LIME_DYE : Material.FILLED_MAP,
          (mapOk ? "<green>✔ " : "<yellow>") + "<b>Live-Karte",
          "Karte im Browser pro Server", "", "<aqua>Klick: ein-/ausschalten"), this::openLiveMaps);
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
      gui.set(26, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
          pl -> setupOp(pl, "done", "extras", () -> openSetup(pl)));
      gui.open(p);
    });
  }

  // ---------------------------------------------------------------- Moderation

  private static final List<String> DURATIONS = List.of("30m", "1h", "6h", "1d", "3d", "7d", "30d", "dauerhaft");

  void openModeration(Player p) {
    bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Moderation");
      int slot = 0;
      for (Object o : Json.arr(data.get("online"))) {
        Map<String, Object> pl = Json.obj(o);
        String name = s(pl, "name");
        if (slot >= 36) {
          break;
        }
        boolean staff = Boolean.TRUE.equals(pl.get("staff"));
        gui.set(slot++, Text.item(Material.PLAYER_HEAD, (staff ? "<gold>" : "<white>") + "<b>" + Text.esc(name),
            "Auf: <white>" + Text.esc(s(pl, "server")),
            Boolean.TRUE.equals(pl.get("muted")) ? "<red>stummgeschaltet" : "",
            staff ? "<gold>Team" : "",
            "", "<aqua>Klick: Aktionen"), x -> openTarget(x, name));
      }
      if (slot == 0) {
        gui.set(13, Text.item(Material.PAPER, "<gray>Niemand online"), null);
      }
      int open = data.get("openReports") instanceof Number n ? n.intValue() : 0;
      int active = Json.arr(data.get("active")).size();
      if (plugin.isAdmin(p)) {
        gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), back());
      }
      gui.set(47, Text.item(Material.WRITABLE_BOOK, (open > 0 ? "<gold><b>" : "<white><b>") + "Reports (" + open + " offen)",
          "Meldungen von Spielern"), this::openReports);
      gui.set(49, Text.item(Material.IRON_BARS, "<white><b>Aktive Strafen (" + active + ")",
          "Banns und Stummschaltungen", "Klick auf einen Eintrag hebt ihn auf"), this::openActive);
      gui.set(51, Text.item(Material.SPYGLASS, "<white><b>Spieler suchen",
          "Auch wer gerade offline ist"), pl -> {
            pl.closeInventory();
            plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl, dialogs(meta), "Spieler suchen", "Minecraft-Name",
                "/history ", n -> {
                  if (n.matches("\\.?[A-Za-z0-9_]{1,16}")) {
                    openTarget(pl, n);
                  } else {
                    pl.sendRichMessage(Text.PREFIX + "<red>Ungültiger Name.");
                  }
                }));
          });
      gui.set(53, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openModeration);
      gui.open(p);
    });
  }

  /** Aktionen für einen Spieler (online oder offline). */
  void openTarget(Player p, String name) {
    bridge().request(p, "history", Map.of("name", name), data -> {
      String n = s(data, "name");
      boolean online = Boolean.TRUE.equals(data.get("online"));
      boolean staff = Boolean.TRUE.equals(data.get("staff"));
      Map<String, Object> ban = data.get("ban") == null ? null : Json.obj(data.get("ban"));
      Map<String, Object> mute = data.get("mute") == null ? null : Json.obj(data.get("mute"));
      List<Object> entries = Json.arr(data.get("entries"));
      Gui gui = new Gui(3, "<gold>" + Text.esc(n) + (online ? " <green>●" : " <dark_gray>○"));
      gui.set(4, Text.item(Material.PLAYER_HEAD, "<white><b>" + Text.esc(n),
          online ? "Online auf <white>" + Text.esc(s(data, "server")) : "Gerade offline",
          staff ? "<gold>Team – nur Admins dürfen hier strafen" : "",
          entries.isEmpty() ? "<green>Bisher keine Strafen" : "<yellow>" + entries.size() + " Einträge im Verlauf",
          ban != null ? "<red>Gebannt (" + Text.esc(s(ban, "remaining")) + ")" : "",
          mute != null ? "<red>Stumm (" + Text.esc(s(mute, "remaining")) + ")" : ""), null);
      gui.set(10, Text.item(Material.YELLOW_DYE, "<yellow><b>Verwarnen", "Mit Grund – wird ihm angezeigt"), pl -> {
        pl.closeInventory();
        plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl, dialogs(meta), "Verwarnung für " + n, "Grund",
            "/warn " + n + " ", r -> bridge().cmd(pl, "warn", n, r)));
      });
      gui.set(11, Text.item(Material.LEATHER_BOOTS, "<gold><b>Kicken", online ? "Vom Netzwerk werfen" : "<red>ist offline"),
          pl -> {
            pl.closeInventory();
            plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl, dialogs(meta), n + " kicken", "Grund (optional)",
                "/kick " + n + " ", r -> bridge().cmd(pl, "kick", n, r)));
          });
      if (mute == null) {
        gui.set(12, Text.item(Material.WHITE_WOOL, "<white><b>Stummschalten", "Dauer und Grund wählen"), pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().punish(pl, dialogs(meta), "mute", n));
        });
      } else {
        gui.set(12, Text.item(Material.LIME_DYE, "<green><b>Stummschaltung aufheben",
            "Noch " + Text.esc(s(mute, "remaining")), mute.get("reason") == null ? "" : "Grund: " + Text.esc(s(mute, "reason"))),
            pl -> {
              bridge().cmd(pl, "unmute", n);
              plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      if (ban == null) {
        gui.set(13, Text.item(Material.IRON_AXE, "<red><b>Bannen", "Dauer und Grund wählen"), pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().punish(pl, dialogs(meta), "ban", n));
        });
      } else {
        gui.set(13, Text.item(Material.LIME_DYE, "<green><b>Entbannen",
            Text.esc(s(ban, "remaining")), ban.get("reason") == null ? "" : "Grund: " + Text.esc(s(ban, "reason"))), pl -> {
              bridge().cmd(pl, "unban", n);
              plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      gui.set(15, Text.item(Material.BOOK, "<aqua><b>Verlauf im Chat", entries.size() + " Einträge"), pl -> {
        pl.closeInventory();
        bridge().cmd(pl, "history", n);
      });
      if (online) {
        String server = s(data, "server");
        gui.set(16, Text.item(Material.ENDER_PEARL, "<aqua><b>Hinspringen", "Auf " + Text.esc(server)), pl -> {
          pl.closeInventory();
          bridge().cmd(pl, "join", server);
        });
      }
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openModeration);
      gui.open(p);
    });
  }

  void openReports(Player p) {
    bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Offene Reports");
      int slot = 0;
      for (Object o : Json.arr(data.get("reports"))) {
        Map<String, Object> r = Json.obj(o);
        if (slot >= 45) {
          break;
        }
        String id = String.valueOf(((Number) r.get("id")).intValue());
        String target = s(r, "target");
        gui.shift(slot, pl -> {
          bridge().cmd(pl, "reports", "close", id);
          plugin.later(() -> openReports(pl), 10);
        });
        gui.set(slot++, Text.item(Material.PAPER, "<gold>#" + id + " <white>" + Text.esc(target),
            "Von: <white>" + Text.esc(s(r, "reporter")) + " <gray>· " + Text.esc(s(r, "time")),
            r.get("server") == null ? "" : "Auf: <white>" + Text.esc(s(r, "server")),
            "<white>" + Text.esc(s(r, "reason")), "",
            "<aqua>Klick: Spieler-Aktionen", "<green>Shift-Klick: erledigt"), pl -> openTarget(pl, target));
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.LIME_DYE, "<green>Keine offenen Reports ✔"), null);
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openModeration);
      gui.open(p);
    });
  }

  void openActive(Player p) {
    bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Aktive Strafen");
      int slot = 0;
      for (Object o : Json.arr(data.get("active"))) {
        Map<String, Object> x = Json.obj(o);
        if (slot >= 45) {
          break;
        }
        String name = s(x, "name");
        boolean ban = "ban".equals(s(x, "type"));
        gui.set(slot++, Text.item(ban ? Material.IRON_AXE : Material.WHITE_WOOL,
            (ban ? "<red>Bann: " : "<white>Stumm: ") + "<white><b>" + Text.esc(name),
            Text.esc(s(x, "remaining")) + " <gray>· seit " + Text.esc(s(x, "time")),
            "Von: <white>" + Text.esc(s(x, "by")),
            x.get("reason") == null ? "" : "Grund: <white>" + Text.esc(s(x, "reason")), "",
            "<green>Klick: aufheben"), pl -> {
              bridge().cmd(pl, ban ? "unban" : "unmute", name);
              plugin.later(() -> openActive(pl), 10);
            });
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.LIME_DYE, "<green>Keine aktiven Strafen"), null);
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openModeration);
      gui.open(p);
    });
  }

  static List<String> durations() {
    return DURATIONS;
  }

  // ---------------------------------------------------------------- Parkour (Spieler)

  public void openParkour(Player p) {
    Parkour pk = plugin.parkour();
    Gui gui = new Gui(3, "<dark_green>Parkour");
    int slot = 0;
    for (Parkour.Course c : pk.courses.values()) {
      if (!c.enabled || !c.complete() || slot >= 18) {
        continue;
      }
      Parkour.Best rec = c.record();
      Parkour.Best mine = c.records.get(p.getUniqueId().toString());
      gui.set(slot++, Text.item(Material.FEATHER, "<green><b>" + Text.esc(c.name),
          c.checkpoints.size() + " Checkpoints",
          rec == null ? "Noch kein Rekord – sei der Erste!" : "Rekord: <yellow>" + Parkour.time(rec.ms()) + "</yellow> von " + Text.esc(rec.name()),
          mine == null ? "" : "Deine Bestzeit: <aqua>" + Parkour.time(mine.ms()),
          "", "<aqua>Klick: zum Start"), pl -> {
            pl.closeInventory();
            pk.teleportToStart(pl, c);
          });
    }
    if (slot == 0) {
      gui.set(13, Text.item(Material.PAPER, "<gray>Noch keine Strecken", "Admins bauen sie im Admin-Menü"), null);
    }
    if (pk.isRunning(p)) {
      gui.set(22, Text.item(Material.BARRIER, "<red>Aktuellen Versuch aufgeben"), pl -> {
        pl.closeInventory();
        pk.abort(pl, "aufgegeben.");
      });
    } else {
      gui.set(22, Text.item(Material.BARRIER, "<red>Schließen"), Player::closeInventory);
    }
    gui.open(p);
  }

  // ---------------------------------------------------------------- Parkour (Admin)

  void openParkourAdmin(Player p) {
    Parkour pk = plugin.parkour();
    Gui gui = new Gui(4, "<dark_red>Parkour-Strecken");
    int slot = 0;
    for (Parkour.Course c : pk.courses.values()) {
      if (slot >= 27) {
        break;
      }
      gui.set(slot++, Text.item(c.enabled ? Material.FEATHER : Material.GRAY_DYE, "<white><b>" + Text.esc(c.name),
          (c.enabled ? "<green>offen" : "<red>geschlossen") + " <gray>· " + c.checkpoints.size() + " Checkpoints",
          c.finish == null ? "<yellow>Ziel fehlt noch" : "",
          c.records.size() + " Spieler im Ziel",
          "", "<aqua>Klick: bearbeiten"), pl -> openCourse(pl, c.id));
    }
    gui.set(27, Text.item(Material.ARROW, "<gray>Zurück"), back());
    gui.set(31, Text.item(Material.EMERALD, "<green><b>Neue Strecke hier",
        "Der Start kommt dahin, wo du stehst"), pl -> {
          pl.closeInventory();
          plugin.withMeta(pl, meta -> plugin.dialogs().prompt(pl, dialogs(meta), "Neue Parkour-Strecke",
              "Name, z. B. Turm", "/parkour create ", name -> {
                try {
                  Parkour.Course c = pk.create(name, pl.getLocation());
                  pl.sendRichMessage(Text.PREFIX + "<green>Strecke „" + Text.esc(c.name) + "“ angelegt.");
                  openCourse(pl, c.id);
                } catch (IllegalArgumentException e) {
                  pl.sendRichMessage(Text.PREFIX + "<red>" + Text.esc(e.getMessage()));
                }
              }));
        });
    gui.set(35, Text.item(Material.BOOK, "<gray>So geht's",
        "1. Auf den Startblock stellen → Neue Strecke",
        "2. Zu jedem Checkpoint laufen → Checkpoint hier",
        "3. Am Ende → Ziel hier",
        "Druckplatten werden automatisch gesetzt."), null);
    gui.open(p);
  }

  /** Einrichtung einer Strecke. "hier" heißt immer: der Block, in dem deine Füße stehen. */
  public void openCourse(Player p, String id) {
    Parkour pk = plugin.parkour();
    Parkour.Course c = pk.courses.get(id);
    if (c == null) {
      openParkourAdmin(p);
      return;
    }
    Parkour.Best rec = c.record();
    Gui gui = new Gui(4, "<dark_red>Parkour: " + Text.esc(c.name));
    gui.set(4, Text.item(Material.FEATHER, "<white><b>" + Text.esc(c.name),
        (c.enabled ? "<green>offen" : "<red>geschlossen") + " <gray>· " + c.checkpoints.size() + " Checkpoints",
        c.finish == null ? "<yellow>Ziel fehlt noch" : "<green>Strecke vollständig",
        "Sturzhöhe: unter Y=" + (int) c.effectiveFallY() + (c.fallY == null ? " (automatisch)" : ""),
        rec == null ? "Noch kein Rekord" : "Rekord: " + Parkour.time(rec.ms()) + " von " + Text.esc(rec.name())), null);
    Gui.Action reopen = pl -> plugin.later(() -> openCourse(pl, id), 2);
    gui.set(10, Text.item(Parkour.START_PLATE, "<green><b>Start hier", "Goldene Druckplatte"),
        pl -> act(pl, () -> pk.setStart(c, pl.getLocation()), reopen));
    gui.set(11, Text.item(Parkour.CHECKPOINT_PLATE, "<aqua><b>Checkpoint hier hinzufügen",
        "Eiserne Druckplatte · bisher " + c.checkpoints.size(), "Reihenfolge = Reihenfolge des Setzens"),
        pl -> act(pl, () -> pk.addCheckpoint(c, pl.getLocation()), reopen));
    gui.set(12, Text.item(Material.RED_DYE, "<red>Letzten Checkpoint entfernen",
        c.checkpoints.isEmpty() ? "keine vorhanden" : "Checkpoint " + c.checkpoints.size()),
        pl -> act(pl, () -> pk.removeLastCheckpoint(c), reopen));
    gui.set(13, Text.item(Material.WHITE_BANNER, "<gold><b>Ziel hier", "Goldene Druckplatte"),
        pl -> act(pl, () -> pk.setFinish(c, pl.getLocation()), reopen));
    gui.shift(14, pl -> act(pl, () -> {
      pk.setFallY(c, null);
      return "Sturzhöhe wieder automatisch.";
    }, reopen));
    gui.set(14, Text.item(Material.WATER_BUCKET, "<white><b>Sturzhöhe: deine Höhe",
        "Wer tiefer fällt, kommt zum Checkpoint zurück",
        "Aktuell: Y=" + (int) c.effectiveFallY() + (c.fallY == null ? " (automatisch)" : ""),
        "<gray>Shift-Klick: automatisch"), pl -> act(pl, () -> {
          pk.setFallY(c, Math.floor(pl.getLocation().getY()));
          return "Sturzhöhe: unter Y=" + (int) Math.floor(pl.getLocation().getY()) + ".";
        }, reopen));
    gui.shift(15, pl -> act(pl, () -> {
      pk.removeBoard(c);
      return "Bestenliste entfernt.";
    }, reopen));
    gui.set(15, Text.item(Material.GOLD_BLOCK, "<gold><b>Bestenliste hier aufstellen",
        c.board == null ? "Hologramm mit den Top 10" : "Steht schon – Klick versetzt sie",
        c.board == null ? "" : "<gray>Shift-Klick: entfernen"), pl -> act(pl, () -> {
          pk.setBoard(c, pl.getLocation());
          return "Bestenliste aufgestellt.";
        }, reopen));
    gui.set(16, Text.item(c.enabled ? Material.LIME_DYE : Material.GRAY_DYE,
        "<white><b>Strecke: " + (c.enabled ? "<green>offen" : "<red>geschlossen"),
        "<aqua>Klick: " + (c.enabled ? "schließen" : "öffnen")), pl -> act(pl, () -> {
          pk.setEnabled(c, !c.enabled);
          return c.enabled ? "Strecke ist offen." : "Strecke ist geschlossen.";
        }, reopen));
    gui.set(20, Text.item(Material.ENDER_PEARL, "<aqua>Zum Start"), pl -> {
      pl.closeInventory();
      pk.teleportToStart(pl, c);
    });
    gui.set(22, Text.item(Material.CLOCK, "<yellow>Bestzeiten zurücksetzen", c.records.size() + " Einträge"),
        pl -> confirm(pl, "Bestzeiten von " + c.name + " löschen?", x -> {
          pk.resetRecords(c);
          x.sendRichMessage(Text.PREFIX + "<green>Bestzeiten gelöscht.");
          openCourse(x, id);
        }, x -> openCourse(x, id)));
    gui.set(24, Text.item(Material.TNT, "<red><b>Strecke löschen", "Druckplatten werden entfernt"),
        pl -> confirm(pl, c.name + " wirklich löschen?", x -> {
          pk.delete(c);
          x.sendRichMessage(Text.PREFIX + "<green>Strecke gelöscht.");
          openParkourAdmin(x);
        }, x -> openCourse(x, id)));
    gui.set(31, Text.item(Material.ARROW, "<gray>Zurück"), this::openParkourAdmin);
    gui.open(p);
  }

  private interface Change {
    String run();
  }

  /** Führt eine Änderung aus, meldet das Ergebnis und öffnet das Menü wieder. */
  private static void act(Player p, Change change, Gui.Action then) {
    try {
      p.sendRichMessage(Text.PREFIX + "<green>" + change.run());
    } catch (IllegalArgumentException e) {
      p.sendRichMessage(Text.PREFIX + "<red>" + Text.esc(e.getMessage()));
    }
    then.run(p);
  }

  private static void confirm(Player p, String question, Gui.Action yes, Gui.Action no) {
    Gui c = new Gui(3, "<dark_red>" + Text.esc(question));
    c.set(11, Text.item(Material.RED_CONCRETE, "<red><b>Ja"), yes);
    c.set(15, Text.item(Material.LIME_CONCRETE, "<green>Nein"), no);
    c.open(p);
  }
}
