package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.lobby.world.LobbyObjects;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Admin-Menü für Portale, NPCs und Orte (Warps) in der Lobby. */
final class ObjectMenus {

  private final Menus menus;

  ObjectMenus(Menus menus) {
    this.menus = menus;
  }

  /** Holt die Serverliste (für die Zielauswahl) und ruft dann then mit den Zielen auf. */
  void withTargets(Player p, java.util.function.BiConsumer<Boolean, List<String>> then) {
    menus.plugin.withMeta(p, meta -> menus.bridge().request(p, "servers", null, data -> {
      menus.plugin.objects().updateStatus(data);
      then.accept(Boolean.TRUE.equals(meta.get("dialogs")), menus.plugin.objects().targetIds());
    }));
  }

  void openObjects(Player p) {
    WorldObjects o = menus.plugin.objects();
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
    gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), menus.back());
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
          withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(48, Text.item(Material.CYAN_DYE, "<aqua>Portal: Ecke 1 hier",
        menus.plugin.selectionInfo(p, 1)), pl -> {
          menus.plugin.objectsCommand(pl, new String[] {"portal", "pos1"});
          openObjects(pl);
        });
    gui.set(49, Text.item(Material.MAGENTA_DYE, "<aqua>Portal: Ecke 2 hier",
        menus.plugin.selectionInfo(p, 2)), pl -> {
          menus.plugin.objectsCommand(pl, new String[] {"portal", "pos2"});
          openObjects(pl);
        });
    gui.set(50, Text.item(Material.END_PORTAL_FRAME, "<green><b>Portal erstellen",
        "Aus Ecke 1 und Ecke 2 (Blöcke, in die man läuft)"), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createPortal(pl, dialogs, targets));
        });
    gui.set(51, Text.item(Material.LODESTONE, "<green><b>Ort hier speichern",
        "z. B. Parkour-Start – Ziel für Portale/NPCs und /warp"), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), "Ort speichern", "Name (a-z, 0-9, -)",
              "/warp set ", name -> menus.plugin.objectsCommand(pl, new String[] {"warp", "set", name})));
        });
    gui.open(p);
  }

  private void openNpc(Player p, String id) {
    WorldObjects o = menus.plugin.objects();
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
              menus.plugin.dialogs().changeTarget(pl, dialogs, targets, id, n.target.id()));
        });
    gui.set(14, Text.item(Material.PLAYER_HEAD, "<aqua>Skin ändern", "Aktuell: <white>" + Text.esc(n.skin)),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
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
    WorldObjects o = menus.plugin.objects();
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
              menus.plugin.dialogs().changeTarget(pl, dialogs, targets, id, po.target.id()));
        });
    gui.set(16, Text.item(Material.BARRIER, "<red><b>Löschen"), pl -> {
      o.remove(id);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openObjects);
    gui.open(p);
  }

  private void openWarp(Player p, String name) {
    WorldObjects o = menus.plugin.objects();
    Gui gui = new Gui(3, "<dark_red>Ort " + name);
    gui.set(10, Text.item(Material.ENDER_PEARL, "<aqua>Hinteleportieren"), pl -> {
      menus.plugin.objectsCommand(pl, new String[] {"warp", name});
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
}
