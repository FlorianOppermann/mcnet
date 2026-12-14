package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.lobby.parkour.Parkour;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Parkour-Menüs: Strecken für Spieler, Verwaltung der Strecken für Admins. */
public final class ParkourMenus {

  private final Menus menus;

  ParkourMenus(Menus menus) {
    this.menus = menus;
  }

  public void openParkour(Player p) {
    Parkour pk = menus.plugin.parkour();
    Gui gui = new Gui(3, I18n.tr("parkourmenus.parkour"));
    int slot = 0;
    for (Parkour.Course c : pk.courses.values()) {
      if (!c.enabled || !c.complete() || slot >= 18) {
        continue;
      }
      Parkour.Best rec = c.record();
      Parkour.Best mine = c.records.get(p.getUniqueId().toString());
      gui.set(slot++, Text.item(Material.FEATHER, "<green><b>" + Text.esc(c.name),
          I18n.tr("parkourmenus.checkpoints", "size", c.checkpoints.size()),
          rec == null ? I18n.tr("parkourmenus.noch_kein_rekord_sei_erste") : I18n.tr("parkourmenus.rekord_von", "time", Parkour.time(rec.ms()), "rec", Text.esc(rec.name())),
          mine == null ? "" : I18n.tr("parkourmenus.deine_bestzeit", "time", Parkour.time(mine.ms())),
          "", I18n.tr("parkourmenus.klick_zum_start")), pl -> {
            pl.closeInventory();
            pk.teleportToStart(pl, c);
          });
    }
    if (slot == 0) {
      gui.set(13, Text.item(Material.PAPER, I18n.tr("parkourmenus.noch_keine_strecken"), I18n.tr("parkourmenus.admins_bauen_sie_im_admin")), null);
    }
    if (pk.isRunning(p)) {
      gui.set(22, Text.item(Material.BARRIER, I18n.tr("parkourmenus.aktuellen_versuch_aufgeben")), pl -> {
        pl.closeInventory();
        pk.abort(pl, "aufgegeben.");
      });
    } else {
      gui.set(22, Text.item(Material.BARRIER, I18n.tr("parkourmenus.schliessen")), Player::closeInventory);
    }
    gui.open(p);
  }

  void openParkourAdmin(Player p) {
    Parkour pk = menus.plugin.parkour();
    Gui gui = new Gui(4, I18n.tr("parkourmenus.parkour_strecken"));
    int slot = 0;
    for (Parkour.Course c : pk.courses.values()) {
      if (slot >= 27) {
        break;
      }
      gui.set(slot++, Text.item(c.enabled ? Material.FEATHER : Material.GRAY_DYE, "<white><b>" + Text.esc(c.name),
          I18n.tr("parkourmenus.checkpoints_2", "value", (c.enabled ? I18n.tr("parkourmenus.offen") : I18n.tr("parkourmenus.geschlossen")), "size", c.checkpoints.size()),
          c.finish == null ? I18n.tr("parkourmenus.ziel_fehlt_noch") : "",
          I18n.tr("parkourmenus.spieler_im_ziel", "size", c.records.size()),
          "", I18n.tr("parkourmenus.klick_bearbeiten")), pl -> openCourse(pl, c.id));
    }
    gui.set(27, Text.item(Material.ARROW, I18n.tr("parkourmenus.zurueck")), menus.back());
    gui.set(31, Text.item(Material.EMERALD, I18n.tr("parkourmenus.neue_strecke_hier"),
        I18n.tr("parkourmenus.start_kommt_dahin_wo_du")), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), I18n.tr("parkourmenus.neue_parkour_strecke"),
              I18n.tr("parkourmenus.name_z_b_turm"), "/parkour create ", name -> {
                try {
                  Parkour.Course c = pk.create(name, pl.getLocation());
                  pl.sendRichMessage(Text.PREFIX + I18n.tr("parkourmenus.strecke_angelegt", "name", Text.esc(c.name)));
                  openCourse(pl, c.id);
                } catch (IllegalArgumentException e) {
                  pl.sendRichMessage(Text.PREFIX + I18n.tr("parkourmenus.text", "message", Text.esc(e.getMessage())));
                }
              }));
        });
    gui.set(35, Text.item(Material.BOOK, I18n.tr("parkourmenus.so_geht_s"),
        I18n.tr("parkourmenus.1_auf_den_startblock_stellen"),
        I18n.tr("parkourmenus.2_zu_jedem_checkpoint_laufen"),
        I18n.tr("parkourmenus.3_am_ende_ziel_hier"),
        I18n.tr("parkourmenus.druckplatten_werden_automatisch_gesetzt")), null);
    gui.open(p);
  }

  /** Einrichtung einer Strecke. "hier" heißt immer: der Block, in dem deine Füße stehen. */
  public void openCourse(Player p, String id) {
    Parkour pk = menus.plugin.parkour();
    Parkour.Course c = pk.courses.get(id);
    if (c == null) {
      openParkourAdmin(p);
      return;
    }
    Parkour.Best rec = c.record();
    Gui gui = new Gui(4, I18n.tr("parkourmenus.parkour_2", "name", Text.esc(c.name)));
    gui.set(4, Text.item(Material.FEATHER, "<white><b>" + Text.esc(c.name),
        I18n.tr("parkourmenus.checkpoints_2", "value", (c.enabled ? I18n.tr("parkourmenus.offen") : I18n.tr("parkourmenus.geschlossen")), "size", c.checkpoints.size()),
        c.finish == null ? I18n.tr("parkourmenus.ziel_fehlt_noch") : I18n.tr("parkourmenus.strecke_vollstaendig"),
        I18n.tr("parkourmenus.sturzhoehe_unter_y", "value", (int) c.effectiveFallY(), "value2", (c.fallY == null ? I18n.tr("parkourmenus.automatisch") : "")),
        rec == null ? I18n.tr("parkourmenus.noch_kein_rekord") : I18n.tr("parkourmenus.rekord_von_2", "time", Parkour.time(rec.ms()), "rec", Text.esc(rec.name()))), null);
    Gui.Action reopen = pl -> menus.plugin.later(() -> openCourse(pl, id), 2);
    gui.set(10, Text.item(Parkour.START_PLATE, I18n.tr("parkourmenus.start_hier"), I18n.tr("parkourmenus.goldene_druckplatte")),
        pl -> MenuSupport.act(pl, () -> pk.setStart(c, pl.getLocation()), reopen));
    gui.set(11, Text.item(Parkour.CHECKPOINT_PLATE, I18n.tr("parkourmenus.checkpoint_hier_hinzufuegen"),
        I18n.tr("parkourmenus.eiserne_druckplatte_bisher", "size", c.checkpoints.size()), I18n.tr("parkourmenus.reihenfolge_reihenfolge_des_setzens")),
        pl -> MenuSupport.act(pl, () -> pk.addCheckpoint(c, pl.getLocation()), reopen));
    gui.set(12, Text.item(Material.RED_DYE, I18n.tr("parkourmenus.letzten_checkpoint_entfernen"),
        c.checkpoints.isEmpty() ? I18n.tr("parkourmenus.keine_vorhanden") : I18n.tr("parkourmenus.checkpoint", "size", c.checkpoints.size())),
        pl -> MenuSupport.act(pl, () -> pk.removeLastCheckpoint(c), reopen));
    gui.set(13, Text.item(Material.WHITE_BANNER, I18n.tr("parkourmenus.ziel_hier"), I18n.tr("parkourmenus.goldene_druckplatte")),
        pl -> MenuSupport.act(pl, () -> pk.setFinish(c, pl.getLocation()), reopen));
    gui.shift(14, pl -> MenuSupport.act(pl, () -> {
      pk.setFallY(c, null);
      return I18n.tr("parkourmenus.sturzhoehe_wieder_automatisch");
    }, reopen));
    gui.set(14, Text.item(Material.WATER_BUCKET, I18n.tr("parkourmenus.sturzhoehe_deine_hoehe"),
        I18n.tr("parkourmenus.wer_tiefer_faellt_kommt_zum"),
        I18n.tr("parkourmenus.aktuell_y", "value", (int) c.effectiveFallY(), "value2", (c.fallY == null ? I18n.tr("parkourmenus.automatisch") : "")),
        I18n.tr("parkourmenus.shift_klick_automatisch")), pl -> MenuSupport.act(pl, () -> {
          pk.setFallY(c, Math.floor(pl.getLocation().getY()));
          return I18n.tr("parkourmenus.sturzhoehe_unter_y_2", "value", (int) Math.floor(pl.getLocation().getY()));
        }, reopen));
    gui.shift(15, pl -> MenuSupport.act(pl, () -> {
      pk.removeBoard(c);
      return I18n.tr("parkourmenus.bestenliste_entfernt");
    }, reopen));
    gui.set(15, Text.item(Material.GOLD_BLOCK, I18n.tr("parkourmenus.bestenliste_hier_aufstellen"),
        c.board == null ? I18n.tr("parkourmenus.hologramm_mit_den_top_10") : I18n.tr("parkourmenus.steht_schon_klick_versetzt_sie"),
        c.board == null ? "" : I18n.tr("parkourmenus.shift_klick_entfernen")), pl -> MenuSupport.act(pl, () -> {
          pk.setBoard(c, pl.getLocation());
          return I18n.tr("parkourmenus.bestenliste_aufgestellt");
        }, reopen));
    gui.set(16, Text.item(c.enabled ? Material.LIME_DYE : Material.GRAY_DYE,
        I18n.tr("parkourmenus.strecke", "value", (c.enabled ? I18n.tr("parkourmenus.offen") : I18n.tr("parkourmenus.geschlossen"))),
        I18n.tr("parkourmenus.klick", "value", (c.enabled ? I18n.tr("parkourmenus.schliessen_2") : I18n.tr("parkourmenus.oeffnen")))), pl -> MenuSupport.act(pl, () -> {
          pk.setEnabled(c, !c.enabled);
          return c.enabled ? I18n.tr("parkourmenus.strecke_ist_offen") : I18n.tr("parkourmenus.strecke_ist_geschlossen");
        }, reopen));
    gui.set(20, Text.item(Material.ENDER_PEARL, I18n.tr("parkourmenus.zum_start")), pl -> {
      pl.closeInventory();
      pk.teleportToStart(pl, c);
    });
    gui.set(22, Text.item(Material.CLOCK, I18n.tr("parkourmenus.bestzeiten_zuruecksetzen"), I18n.tr("parkourmenus.eintraege", "size", c.records.size())),
        pl -> MenuSupport.confirm(pl, I18n.tr("parkourmenus.bestzeiten_von_loeschen", "name", c.name), x -> {
          pk.resetRecords(c);
          x.sendRichMessage(Text.PREFIX + I18n.tr("parkourmenus.bestzeiten_geloescht"));
          openCourse(x, id);
        }, x -> openCourse(x, id)));
    gui.set(24, Text.item(Material.TNT, I18n.tr("parkourmenus.strecke_loeschen"), I18n.tr("parkourmenus.druckplatten_werden_entfernt")),
        pl -> MenuSupport.confirm(pl, I18n.tr("parkourmenus.wirklich_loeschen", "name", c.name), x -> {
          pk.delete(c);
          x.sendRichMessage(Text.PREFIX + I18n.tr("parkourmenus.strecke_geloescht"));
          openParkourAdmin(x);
        }, x -> openCourse(x, id)));
    gui.set(31, Text.item(Material.ARROW, I18n.tr("parkourmenus.zurueck")), this::openParkourAdmin);
    gui.open(p);
  }
}
