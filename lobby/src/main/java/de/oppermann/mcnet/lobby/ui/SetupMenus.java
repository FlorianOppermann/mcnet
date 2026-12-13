package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.lobby.LobbyConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Menüs des Einrichtungs-Assistenten (erster Server, Regeln, Lobby, Extras). */
public final class SetupMenus {

  private final Menus menus;

  SetupMenus(Menus menus) {
    this.menus = menus;
  }

  private void setupOp(Player p, String op, String step, Runnable then) {
    Map<String, Object> params = new java.util.LinkedHashMap<>();
    params.put("op", op);
    if (step != null) {
      params.put("step", step);
    }
    menus.bridge().request(p, "setup", params, d -> then.run());
  }

  /** Übersicht: vier Schritte mit Haken. */
  public void openSetup(Player p) {
    menus.bridge().request(p, "setup", null, data -> {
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
        boolean ok = MenuSupport.stepDone(data, st[0]);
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
      menus.plugin.withMeta(p, meta -> menus.plugin.dialogs().createServer(p, meta));
      return;
    }
    Gui gui = new Gui(3, "<dark_green>1. Erster Server");
    gui.set(11, Text.item(Material.LIME_DYE, "<green>✔ <b>Du hast schon Server",
        servers.stream().map(String::valueOf).limit(6).map(n -> "<white>" + n).toArray(String[]::new)), null);
    gui.set(13, Text.item(Material.GRASS_BLOCK, "<aqua><b>Weiteren Server anlegen"), pl -> {
      pl.closeInventory();
      menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().createServer(pl, meta));
    });
    gui.set(15, Text.item(Material.COMPASS, "<aqua><b>Server ansehen", "Starten, beitreten, verwalten"), menus.serverMenus::openServers);
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
    gui.open(p);
  }

  @SuppressWarnings("unchecked")
  private void openSetupRules(Player p) {
    menus.plugin.withMeta(p, meta -> menus.bridge().request(p, "setup", null, data -> {
      Map<String, Object> r = data.get("rules") instanceof Map<?, ?> m ? (Map<String, Object>) (Map<?, ?>) m : Map.of();
      boolean wl = Boolean.TRUE.equals(r.get("whitelist"));
      Gui gui = new Gui(3, "<dark_green>2. Regeln & Grenzen");
      gui.set(10, Text.item(wl ? Material.IRON_DOOR : Material.OAK_DOOR,
          "<aqua><b>Whitelist: " + (wl ? "<green>AN" : "<red>AUS"),
          wl ? "Nur eingetragene Spieler kommen rein" : "Jeder mit der Adresse kann joinen",
          "", "<aqua>Klick: umschalten"), pl -> {
            menus.bridge().cmd(pl, "whitelist", wl ? "off" : "on");
            menus.plugin.later(() -> openSetupRules(pl), 10);
          });
      gui.set(11, Text.item(Material.PLAYER_HEAD, "<aqua><b>Spieler & Admins",
          "Whitelist-Einträge, weitere Admins, OP"), menus::openPlayers);
      gui.set(12, Text.item(Material.EMERALD, "<aqua><b>Eigene Server für Spieler",
          "Freigeschaltet: <white>" + MenuSupport.s(r, "creators"),
          "Je Spieler: <white>" + MenuSupport.s(r, "playerServers") + " Server à " + MenuSupport.s(r, "playerRam"),
          "", "<aqua>Klick: Spieler freischalten"), pl -> {
            pl.closeInventory();
            menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), "Spieler freischalten",
                "Spielername – darf dann eigene Server anlegen", "/mc creators add ",
                name -> menus.bridge().cmd(pl, "creators", "add", name));
          });
      gui.set(14, Text.item(Material.REDSTONE, "<aqua><b>Grenzen & Schlafmodus",
          "Gleichzeitig: <white>" + MenuSupport.s(r, "maxrunning") + "</white> · RAM: <white>" + MenuSupport.s(r, "defaultram")
              + "</white> (max. <white>" + MenuSupport.s(r, "maxram") + "</white>)",
          "Schlafen nach <white>" + MenuSupport.s(r, "idle") + " min</white> ohne Spieler",
          "", "<aqua>Klick: ändern"), menus::openSettings);
      gui.set(16, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
          pl -> setupOp(pl, "done", "rules", () -> openSetup(pl)));
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
      gui.open(p);
    }));
  }

  private void openSetupLobby(Player p) {
    LobbyConfig cfg = menus.plugin.config();
    Gui gui = new Gui(3, "<dark_green>3. Lobby gestalten");
    gui.set(10, Text.item(Material.RECOVERY_COMPASS, "<aqua><b>Spawn hier setzen",
        "Hier landen alle beim Betreten der Lobby"), pl -> {
          cfg.setSpawn(pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + "<green>Spawn gesetzt.");
        });
    gui.set(11, Text.item(Material.ARMOR_STAND, "<aqua><b>NPC hier aufstellen",
        "Rechtsklick auf den NPC bringt Spieler zum Server"), pl -> {
          pl.closeInventory();
          menus.objectMenus.withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(12, Text.item(Material.END_PORTAL_FRAME, "<aqua><b>Portale, NPCs & Orte",
        "Portal bauen: Ecke 1, Ecke 2, erstellen"), menus.objectMenus::openObjects);
    boolean building = menus.plugin.isBuilder(p);
    gui.set(14, Text.item(Material.BRICKS, "<aqua><b>Baumodus: " + (building ? "<green>AN" : "<red>AUS"),
        "Kreativ und Schutz aus – nur für dich, zum Umbauen"), pl -> {
          menus.plugin.toggleBuild(pl);
          openSetupLobby(pl);
        });
    gui.set(15, Text.item(Material.OAK_SIGN, "<aqua><b>Text in der Serverliste",
        "MOTD und weitere Einstellungen"), menus::openSettings);
    gui.set(16, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
        pl -> setupOp(pl, "done", "lobby", () -> openSetup(pl)));
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
    gui.open(p);
  }

  private void openSetupExtras(Player p) {
    menus.bridge().request(p, "setup", null, data -> {
      Map<String, Object> dash = MenuSupport.extra(data, "dashboard");
      boolean dashOk = Boolean.TRUE.equals(dash.get("ok"));
      boolean discordOk = Boolean.TRUE.equals(MenuSupport.extra(data, "discord").get("ok"));
      boolean bedrockOk = Boolean.TRUE.equals(MenuSupport.extra(data, "bedrock").get("ok"));
      boolean mapOk = Boolean.TRUE.equals(MenuSupport.extra(data, "map").get("ok"));
      Gui gui = new Gui(3, "<dark_green>4. Extras");
      gui.set(10, Text.item(dashOk ? Material.LIME_DYE : Material.PAPER,
          (dashOk ? "<green>✔ " : "<yellow>") + "<b>Web-Dashboard",
          dashOk ? "Klick: Code für dein Konto holen" : "Auf dem Server einmal ausführen:",
          dashOk ? "" : "<white>sudo mcnet dashboard"), pl -> {
            pl.closeInventory();
            if (dashOk) {
              menus.bridge().cmd(pl, "web");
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
          "Karte im Browser pro Server", "", "<aqua>Klick: ein-/ausschalten"), menus::openLiveMaps);
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openSetup);
      gui.set(26, Text.item(Material.LIME_DYE, "<green><b>Fertig ✔", "Schritt abhaken"),
          pl -> setupOp(pl, "done", "extras", () -> openSetup(pl)));
      gui.open(p);
    });
  }
}
