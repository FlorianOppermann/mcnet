package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.lobby.world.LobbyObjects;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import java.util.List;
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
    Gui gui = new Gui(6, I18n.tr("objectmenus.portale_npcs_orte"));
    int slot = 0;
    for (LobbyObjects.Npc n : o.data.npcs.values()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.PLAYER_HEAD, I18n.tr("objectmenus.npc", "id", n.id),
          I18n.tr("objectmenus.ziel", "target", n.target.id()), I18n.tr("objectmenus.skin", "skin", Text.esc(n.skin)), "",
          I18n.tr("objectmenus.klick_bearbeiten")), pl -> openNpc(pl, n.id));
    }
    for (LobbyObjects.Portal po : o.data.portals.values()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.END_PORTAL_FRAME, I18n.tr("objectmenus.portal", "id", po.id),
          I18n.tr("objectmenus.ziel", "target", po.target.id()), "", I18n.tr("objectmenus.klick_bearbeiten")),
          pl -> openPortal(pl, po.id));
    }
    for (String b : o.data.boards.keySet()) {
      if (slot >= 45) {
        break;
      }
      gui.set(slot++, Text.item(Material.GOLD_BLOCK, I18n.tr("objectmenus.bestenliste", "b", b),
          I18n.tr("objectmenus.hologramm_mit_spielzeit_rangliste"), "", I18n.tr("objectmenus.klick_entfernen")), pl -> {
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
      gui.set(slot++, Text.item(Material.LODESTONE, I18n.tr("objectmenus.ort", "w", w),
          I18n.tr("objectmenus.ziel_fuer_portale_npcs_warp", "w", w), I18n.tr("objectmenus.spieler_warp", "w", w), "",
          I18n.tr("objectmenus.klick_bearbeiten")), pl -> openWarp(pl, w));
    }
    gui.set(45, Text.item(Material.ARROW, I18n.tr("objectmenus.zurueck")), menus.back());
    gui.set(46, Text.item(Material.GOLD_BLOCK, I18n.tr("objectmenus.bestenliste_hier_aufstellen"),
        I18n.tr("objectmenus.hologramm_wer_am_meisten_gespielt")), pl -> {
          String id = o.data.newId("b");
          o.data.boards.put(id, LobbyObjects.Loc.of(pl.getLocation().clone().add(0, 2.2, 0)));
          o.data.save();
          o.rebuild();
          pl.sendRichMessage(Text.PREFIX + I18n.tr("objectmenus.bestenliste_aufgestellt"));
          openObjects(pl);
        });
    gui.set(47, Text.item(Material.ARMOR_STAND, I18n.tr("objectmenus.npc_hier_erstellen"),
        I18n.tr("objectmenus.an_deiner_position_mit_deiner")), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(48, Text.item(Material.CYAN_DYE, I18n.tr("objectmenus.portal_ecke_1_hier"),
        menus.plugin.selectionInfo(p, 1)), pl -> {
          menus.plugin.objectsCommand(pl, new String[] {"portal", "pos1"});
          openObjects(pl);
        });
    gui.set(49, Text.item(Material.MAGENTA_DYE, I18n.tr("objectmenus.portal_ecke_2_hier"),
        menus.plugin.selectionInfo(p, 2)), pl -> {
          menus.plugin.objectsCommand(pl, new String[] {"portal", "pos2"});
          openObjects(pl);
        });
    gui.set(50, Text.item(Material.END_PORTAL_FRAME, I18n.tr("objectmenus.portal_erstellen"),
        I18n.tr("objectmenus.aus_ecke_1_und_ecke")), pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createPortal(pl, dialogs, targets));
        });
    gui.set(51, Text.item(Material.LODESTONE, I18n.tr("objectmenus.ort_hier_speichern"),
        I18n.tr("objectmenus.z_b_parkour_start_ziel")), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), I18n.tr("objectmenus.ort_speichern"), I18n.tr("objectmenus.name_a_z_0_9"),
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
    Gui gui = new Gui(3, I18n.tr("objectmenus.npc_2", "id", id));
    gui.set(10, Text.item(Material.ENDER_PEARL, I18n.tr("objectmenus.hinteleportieren")), pl -> {
      Location l = n.loc.toLocation();
      if (l != null) {
        pl.teleport(l);
      }
      pl.closeInventory();
    });
    gui.set(11, Text.item(Material.ARMOR_STAND, I18n.tr("objectmenus.hierher_verschieben"),
        I18n.tr("objectmenus.deine_position_und_blickrichtung")), pl -> {
          o.moveNpc(id, pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + I18n.tr("objectmenus.npc_verschoben"));
          pl.closeInventory();
        });
    gui.set(12, Text.item(Material.COMPASS, I18n.tr("objectmenus.ziel_aendern"), I18n.tr("objectmenus.aktuell", "target", n.target.id())),
        pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) ->
              menus.plugin.dialogs().changeTarget(pl, dialogs, targets, id, n.target.id()));
        });
    gui.set(14, Text.item(Material.PLAYER_HEAD, I18n.tr("objectmenus.skin_aendern"), I18n.tr("objectmenus.aktuell_2", "skin", Text.esc(n.skin))),
        pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl,
              Boolean.TRUE.equals(meta.get("dialogs")), I18n.tr("objectmenus.skin_aendern_2"), "Minecraft-Name",
              "/npc skin ", skin -> {
                if (skin.matches("[A-Za-z0-9_]{1,16}")) {
                  o.setNpcSkin(id, skin);
                  pl.sendRichMessage(Text.PREFIX + I18n.tr("objectmenus.skin_geaendert"));
                } else {
                  pl.sendRichMessage(Text.PREFIX + I18n.tr("objectmenus.ungueltiger_name"));
                }
              }));
        });
    gui.set(16, Text.item(Material.BARRIER, I18n.tr("objectmenus.loeschen")), pl -> {
      o.remove(id);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, I18n.tr("objectmenus.zurueck")), this::openObjects);
    gui.open(p);
  }

  private void openPortal(Player p, String id) {
    WorldObjects o = menus.plugin.objects();
    LobbyObjects.Portal po = o.data.portals.get(id);
    if (po == null) {
      openObjects(p);
      return;
    }
    Gui gui = new Gui(3, I18n.tr("objectmenus.portal_2", "id", id));
    gui.set(10, Text.item(Material.ENDER_PEARL, I18n.tr("objectmenus.hinteleportieren")), pl -> {
      Location top = po.top();
      if (top != null) {
        pl.teleport(top);
      }
      pl.closeInventory();
    });
    gui.set(12, Text.item(Material.COMPASS, I18n.tr("objectmenus.ziel_aendern"), I18n.tr("objectmenus.aktuell", "target", po.target.id())),
        pl -> {
          pl.closeInventory();
          withTargets(pl, (dialogs, targets) ->
              menus.plugin.dialogs().changeTarget(pl, dialogs, targets, id, po.target.id()));
        });
    gui.set(16, Text.item(Material.BARRIER, I18n.tr("objectmenus.loeschen")), pl -> {
      o.remove(id);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, I18n.tr("objectmenus.zurueck")), this::openObjects);
    gui.open(p);
  }

  private void openWarp(Player p, String name) {
    WorldObjects o = menus.plugin.objects();
    Gui gui = new Gui(3, I18n.tr("objectmenus.ort_2", "name", name));
    gui.set(10, Text.item(Material.ENDER_PEARL, I18n.tr("objectmenus.hinteleportieren")), pl -> {
      menus.plugin.objectsCommand(pl, new String[] {"warp", name});
      pl.closeInventory();
    });
    gui.set(12, Text.item(Material.LODESTONE, I18n.tr("objectmenus.hierher_verschieben")), pl -> {
      o.setWarp(name, pl.getLocation());
      pl.sendRichMessage(Text.PREFIX + I18n.tr("objectmenus.ort_verschoben"));
      pl.closeInventory();
    });
    gui.set(16, Text.item(Material.BARRIER, I18n.tr("objectmenus.loeschen")), pl -> {
      o.remove(name);
      openObjects(pl);
    });
    gui.set(22, Text.item(Material.ARROW, I18n.tr("objectmenus.zurueck")), this::openObjects);
    gui.open(p);
  }
}
