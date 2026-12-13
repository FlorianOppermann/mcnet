package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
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
      Gui gui = new Gui(6, "<dark_aqua>Server <gray>(" + data.get("running") + "/"
          + data.get("maxRunning") + " laufen)");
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
            "<gray>Spieler: <white>" + MenuSupport.s(srv, "players"),
            srv.containsKey("direct") ? "<yellow>Direkt: <white>" + Text.esc(MenuSupport.s(srv, "direct")) : "",
            srv.containsKey("directOnly") ? "<gray>Nur per Direktverbindung (Mehrspieler-Menü)" : "",
            srv.get("pregen") instanceof Map<?, ?> pg ? "<gold>Welt wird vorgeneriert: <white>"
                + Text.esc(String.valueOf(pg.get("text"))) : "",
            Boolean.TRUE.equals(srv.get("playerServer")) ? "<light_purple>Spieler-Server von " + Text.esc(MenuSupport.s(srv, "owner"))
                + ("private".equals(MenuSupport.s(srv, "access")) ? " · privat" : "") : "",
            MenuSupport.maintLine(srv),
            "<aqua>Klick: beitreten",
            own ? "<gold>Shift-Klick: verwalten" : ""), pl -> {
              pl.closeInventory();
              menus.bridge().cmd(pl, "join", name);
            });
      }
      if (Boolean.TRUE.equals(meta.get("creator"))) {
        Object quota = meta.getOrDefault("quota", 0);
        boolean free = quota instanceof Number n && n.intValue() > 0;
        gui.set(49, Text.item(free ? Material.EMERALD : Material.GRAY_DYE,
            free ? "<green><b>Eigener Server" : "<gray>Eigener Server",
            free ? "Bis " + MenuSupport.s(meta, "playerRam") + " RAM · startet privat" : "Du hast schon deinen Server",
            free ? "Freunde einladen: /invite oder Shift-Klick" : "Shift-Klick auf ihn: verwalten"),
            free ? this::newServer : null);
      }
      if (list.isEmpty()) {
        gui.set(22, Text.item(Material.PAPER, "<gray>Noch keine Server",
            menus.plugin.isAdmin(p) ? "Erstelle einen mit dem Smaragd unten." : "Frag einen Admin."), null);
      }
      if (menus.plugin.isAdmin(p)) {
        gui.set(49, Text.item(Material.EMERALD, "<green><b>Neuer Server", "Server zusammenstellen"),
            this::newServer);
        gui.set(48, Text.item(Material.BOOKSHELF, "<green><b>Aus Vorlage", "Gespeicherte Vorlagen"),
            this::openTemplates);
      }
      gui.set(45, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openServers);
      if (!menus.plugin.parkour().courses.isEmpty()) {
        gui.set(46, Text.item(Material.FEATHER, "<green><b>Parkour", "Strecken in der Lobby mit Zeitmessung"),
            menus.parkourMenus()::openParkour);
      }
      gui.set(53, Text.item(Material.BARRIER, "<red>Schließen"), Player::closeInventory);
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
        p.sendRichMessage(Text.PREFIX + "<red>Server nicht gefunden.");
        return;
      }
      boolean running = "running".equals(MenuSupport.s(srv, "status"));
      boolean priv = "private".equals(MenuSupport.s(srv, "access"));
      Gui gui = new Gui(3, "<dark_purple>Dein Server: " + name);
      gui.set(10, running
          ? Text.item(Material.RED_CONCRETE, "<red>Stoppen")
          : Text.item(Material.LIME_CONCRETE, "<green>Starten & beitreten"), pl -> {
            pl.closeInventory();
            menus.bridge().cmd(pl, running ? "stop" : "join", name);
          });
      gui.set(11, Text.item(Material.REPEATER, "<yellow>Neu starten", "Mit 30 s Countdown"), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "restart", name, "30");
      });
      Object members = srv.get("members");
      gui.set(13, Text.item(Material.PLAYER_HEAD, "<aqua>Freunde einladen",
          "Eingeladen: <white>" + (members == null || Json.arr(members).isEmpty() ? "niemand"
              : Text.esc(String.join(", ", Json.arr(members).stream().map(String::valueOf).toList()))),
          "Eingeladene dürfen auch ohne Whitelist ins Netzwerk"), pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().invite(pl, MenuSupport.dialogs(meta), name));
          });
      gui.set(14, Text.item(Material.TRIPWIRE_HOOK, priv ? "<white>Privat <gray>– nur Eingeladene" : "<white>Offen <gray>– für alle",
          "<aqua>Klick: " + (priv ? "für alle öffnen" : "privat machen")), pl -> {
            menus.bridge().cmd(pl, "access", name, priv ? "open" : "private");
            menus.plugin.later(() -> openOwn(pl, name), 10);
          });
      gui.set(15, Text.item(Material.DIAMOND, "<aqua>Mich zum OP machen", running ? "" : "<red>Server muss laufen"), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "op", name, pl.getName());
      });
      gui.set(16, Text.item(Material.TNT, "<red>Server löschen", "Welt und alles – endgültig"), pl -> {
        Gui c = new Gui(3, "<dark_red>" + name + " wirklich löschen?");
        c.set(11, Text.item(Material.RED_CONCRETE, "<red><b>Ja, endgültig löschen"), x -> {
          x.closeInventory();
          menus.bridge().cmd(x, "delete", name, "confirm");
        });
        c.set(15, Text.item(Material.LIME_CONCRETE, "<green>Nein, behalten"), x -> openOwn(x, name));
        c.open(pl);
      });
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openServers);
      gui.open(p);
    });
  }

  void openManage(Player p) {
    menus.bridge().request(p, "servers", null, data -> {
      String host = data.containsKey("hostFreeMb") ? String.format(java.util.Locale.GERMANY,
          " <gray>(%.1f GB RAM frei)", ((Number) data.get("hostFreeMb")).doubleValue() / 1024) : "";
      Gui gui = new Gui(6, "<dark_red>Server verwalten" + host);
      int slot = 0;
      for (Map<String, Object> srv : MenuSupport.servers(data)) {
        String name = MenuSupport.s(srv, "name");
        String status = MenuSupport.s(srv, "status");
        gui.set(slot++, Text.item(MenuSupport.statusMaterial(status), "<white><b>" + name,
            MenuSupport.typeLine(srv) + " <gray>· " + MenuSupport.s(srv, "ram"),
            MenuSupport.statusText(status),
            MenuSupport.usageLine(srv),
            "<gray>Erstellt von: <white>" + Text.esc(MenuSupport.s(srv, "owner")),
            "",
            "<aqua>Klick: verwalten"), pl -> openServer(pl, srv));
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), menus.back());
      gui.set(49, Text.item(Material.EMERALD, "<green><b>Neuer Server"), this::newServer);
      gui.set(50, Text.item(Material.BOOKSHELF, "<green><b>Vorlagen"), this::openTemplates);
      gui.set(53, Text.item(Material.CLOCK, "<yellow>Aktualisieren"), this::openManage);
      gui.open(p);
    });
  }

  private void openServer(Player p, Map<String, Object> srv) {
    String name = MenuSupport.s(srv, "name");
    boolean running = "running".equals(MenuSupport.s(srv, "status"));
    Gui gui = new Gui(4, "<dark_red>" + name);
    boolean always = Boolean.TRUE.equals(srv.get("alwaysOn"));
    gui.set(19, Text.item(Material.BEACON, "<white>Immer an: " + (always ? "<green>AN" : "<red>AUS"),
        "Kein Schlafmodus, startet automatisch"), pl -> {
          menus.bridge().cmd(pl, "always", name, always ? "off" : "on");
          menus.plugin.later(() -> openManage(pl), 10);
        });
    gui.set(20, Text.item(Material.REPEATER, "<yellow>Neu starten", "Mit 30 s Countdown im Chat",
        running ? "" : "<red>läuft gerade nicht"), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "restart", name, "30");
        });
    gui.set(21, Text.item(Material.CHEST, "<aqua>Plugins / Mods", "Installieren und entfernen"),
        pl -> openPlugins(pl, name));
    gui.set(23, Text.item(Material.SLIME_BALL, "<aqua>Klonen", "Kopie samt Welt (Server gestoppt)"),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().cloneServer(pl, MenuSupport.dialogs(meta), name));
        });
    gui.set(24, Text.item(Material.BOOKSHELF, "<aqua>Als Vorlage speichern"), pl -> {
      pl.closeInventory();
      menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().saveTemplate(pl, MenuSupport.dialogs(meta), name));
    });
    gui.set(25, Text.item(Material.TNT, "<red>Welt zurücksetzen",
        Boolean.TRUE.equals(srv.get("hasMap")) ? "Map wird neu eingesetzt" : "Neue Welt wird erzeugt",
        "Server muss gestoppt sein"), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "reset", name);
        });
    gui.set(26, Text.item(Material.FILLED_MAP, "<aqua>Neue Map", "Link zu einer Map-Zip",
        "Server muss gestoppt sein"), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().newMap(pl, MenuSupport.dialogs(meta), name));
        });
    gui.set(4, Text.item(MenuSupport.statusMaterial(MenuSupport.s(srv, "status")), "<white><b>" + name,
        MenuSupport.s(srv, "type") + " " + MenuSupport.ver(srv) + " · " + MenuSupport.s(srv, "ram"),
        MenuSupport.statusText(MenuSupport.s(srv, "status"))), null);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Beitreten"), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "join", name);
    });
    gui.set(11, Text.item(Material.LIME_DYE, "<green>Starten"), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "start", name);
    });
    gui.set(12, Text.item(Material.GRAY_DYE, "<gray>Stoppen", "Spieler kommen in die Lobby,",
        "die Welt bleibt erhalten"), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "stop", name);
        });
    boolean chatOn = !Boolean.FALSE.equals(srv.get("chat"));
    gui.set(13, Text.item(chatOn ? Material.LIME_DYE : Material.GRAY_DYE,
        "<white>Netzwerk-Chat: " + (chatOn ? "<green>AN" : "<red>AUS"),
        "Klick zum " + (chatOn ? "Abtrennen" : "Verbinden")), pl -> {
          menus.bridge().cmd(pl, "chat", chatOn ? "off" : "on", name);
          menus.plugin.later(() -> openManage(pl), 10);
        });
    gui.set(14, Text.item(Material.BOOK, "<yellow>Logs", "Letzte 20 Zeilen im Chat"), pl -> {
      pl.closeInventory();
      menus.bridge().cmd(pl, "logs", name, "20");
    });
    gui.set(15, Text.item(Material.NETHER_STAR, "<gold>OP vergeben", "Server muss laufen"),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), "OP auf " + name, "Spielername",
              "/mc op " + name + " ", n -> menus.bridge().cmd(pl, "op", name, n)));
        });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen", "Server samt Welt – endgültig!"),
        pl -> confirmDelete(pl, name));
    boolean livemap = Boolean.TRUE.equals(srv.get("livemap"));
    gui.set(29, Text.item(Material.FILLED_MAP, "<white>Live-Karte: " + (livemap ? "<green>AN" : "<red>AUS"),
        livemap ? "Spieler finden sie mit /map" : "Draufsicht mit Spielern im Browser",
        "<aqua>Klick: " + (livemap ? "ausschalten" : "einschalten")), pl -> {
          menus.bridge().cmd(pl, "livemap", name, livemap ? "off" : "on");
          menus.plugin.later(() -> openManage(pl), 10);
        });
    boolean maint = srv.get("maintenance") != null;
    gui.set(28, Text.item(Material.IRON_PICKAXE, "<white>Wartung: " + (maint ? "<red>AN" : "<green>AUS"),
        maint ? MenuSupport.maintLine(srv) : "Nur Admins und Moderatoren kommen rein",
        "<aqua>Klick: " + (maint ? "beenden" : "einschalten")), pl -> {
          pl.closeInventory();
          if (maint) {
            menus.bridge().cmd(pl, "maintenance", name, "off");
          } else {
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().maintenanceOn(pl, MenuSupport.dialogs(meta), name));
          }
        });
    gui.set(31, Text.item(Material.ARROW, "<gray>Zurück"), this::openManage);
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
        gui.set(slot++, Text.item(Material.PAPER, "<white>" + Text.esc(f), "<red>Klick: entfernen"), pl -> {
          menus.bridge().cmd(pl, "plugins", server, "remove", f);
          menus.plugin.later(() -> openPlugins(pl, server), 10);
        });
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openManage);
      gui.set(49, Text.item(Material.SPYGLASS, "<green><b>Auf Modrinth suchen"), pl -> {
        pl.closeInventory();
        menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().pluginSearch(pl, MenuSupport.dialogs(meta), server,
            q -> openSearch(pl, server, q)));
      });
      if (Boolean.TRUE.equals(data.get("running"))) {
        gui.set(53, Text.item(Material.REPEATER, "<yellow>Neu starten", "Damit Änderungen wirken"), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "restart", server, "30");
        });
      }
      gui.open(p);
    });
  }

  private void openSearch(Player p, String server, String query) {
    p.sendRichMessage(Text.PREFIX + "<gray>Suche „" + Text.esc(query) + "“ …");
    menus.bridge().request(p, "pluginsearch", Map.of("server", server, "query", query), data -> {
      Gui gui = new Gui(3, "<dark_red>Modrinth: " + Text.esc(query.length() > 20 ? query.substring(0, 20) : query));
      int slot = 0;
      for (Object o : Json.arr(data.get("hits"))) {
        Map<String, Object> h = Json.obj(o);
        String slug = MenuSupport.s(h, "slug");
        long dl = h.get("downloads") instanceof Number n ? n.longValue() : 0;
        gui.set(slot++, Text.item(Material.ENCHANTED_BOOK, "<white>" + Text.esc(MenuSupport.s(h, "title")),
            Text.esc(MenuSupport.s(h, "description")), "<dark_gray>" + dl / 1000 + "k Downloads", "",
            "<green>Klick: installieren"), pl -> {
              menus.bridge().cmd(pl, "plugins", server, "add", slug);
              menus.plugin.later(() -> openPlugins(pl, server), 40);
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

  void openTemplates(Player p) {
    menus.bridge().request(p, "templates", null, data -> {
      Gui gui = new Gui(6, "<dark_red>Vorlagen");
      int slot = 0;
      for (Object o : Json.arr(data.get("templates"))) {
        Map<String, Object> t = Json.obj(o);
        String name = MenuSupport.s(t, "name");
        String extra = Boolean.TRUE.equals(t.get("world")) ? "mit Welt"
            : Boolean.TRUE.equals(t.get("files")) ? "mit Plugins/Configs" : "nur Einstellungen";
        if (slot >= 45) {
          break;
        }
        gui.shift(slot, pl -> {
          menus.bridge().cmd(pl, "template", "delete", name);
          menus.plugin.later(() -> openTemplates(pl), 10);
        });
        gui.set(slot++, Text.item(Material.KNOWLEDGE_BOOK, "<white><b>" + name,
            MenuSupport.s(t, "type") + " " + MenuSupport.s(t, "version") + (MenuSupport.s(t, "ram").isEmpty() ? "" : " · " + MenuSupport.s(t, "ram")),
            extra + (Boolean.TRUE.equals(t.get("map")) ? " · Map" : ""), "",
            "<green>Klick: Server daraus erstellen", "<red>Shift-Klick: löschen"), pl -> {
              pl.closeInventory();
              menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().fromTemplate(pl, MenuSupport.dialogs(meta), name));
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
          menus.bridge().cmd(pl, "delete", name, "confirm");
        });
    gui.set(15, Text.item(Material.LIME_CONCRETE, "<green>Nein, behalten"), this::openManage);
    gui.open(p);
  }
}
