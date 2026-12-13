package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.lobby.parkour.Parkour;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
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

  void openParkourAdmin(Player p) {
    Parkour pk = menus.plugin.parkour();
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
    gui.set(27, Text.item(Material.ARROW, "<gray>Zurück"), menus.back());
    gui.set(31, Text.item(Material.EMERALD, "<green><b>Neue Strecke hier",
        "Der Start kommt dahin, wo du stehst"), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), "Neue Parkour-Strecke",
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
    Parkour pk = menus.plugin.parkour();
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
    Gui.Action reopen = pl -> menus.plugin.later(() -> openCourse(pl, id), 2);
    gui.set(10, Text.item(Parkour.START_PLATE, "<green><b>Start hier", "Goldene Druckplatte"),
        pl -> MenuSupport.act(pl, () -> pk.setStart(c, pl.getLocation()), reopen));
    gui.set(11, Text.item(Parkour.CHECKPOINT_PLATE, "<aqua><b>Checkpoint hier hinzufügen",
        "Eiserne Druckplatte · bisher " + c.checkpoints.size(), "Reihenfolge = Reihenfolge des Setzens"),
        pl -> MenuSupport.act(pl, () -> pk.addCheckpoint(c, pl.getLocation()), reopen));
    gui.set(12, Text.item(Material.RED_DYE, "<red>Letzten Checkpoint entfernen",
        c.checkpoints.isEmpty() ? "keine vorhanden" : "Checkpoint " + c.checkpoints.size()),
        pl -> MenuSupport.act(pl, () -> pk.removeLastCheckpoint(c), reopen));
    gui.set(13, Text.item(Material.WHITE_BANNER, "<gold><b>Ziel hier", "Goldene Druckplatte"),
        pl -> MenuSupport.act(pl, () -> pk.setFinish(c, pl.getLocation()), reopen));
    gui.shift(14, pl -> MenuSupport.act(pl, () -> {
      pk.setFallY(c, null);
      return "Sturzhöhe wieder automatisch.";
    }, reopen));
    gui.set(14, Text.item(Material.WATER_BUCKET, "<white><b>Sturzhöhe: deine Höhe",
        "Wer tiefer fällt, kommt zum Checkpoint zurück",
        "Aktuell: Y=" + (int) c.effectiveFallY() + (c.fallY == null ? " (automatisch)" : ""),
        "<gray>Shift-Klick: automatisch"), pl -> MenuSupport.act(pl, () -> {
          pk.setFallY(c, Math.floor(pl.getLocation().getY()));
          return "Sturzhöhe: unter Y=" + (int) Math.floor(pl.getLocation().getY()) + ".";
        }, reopen));
    gui.shift(15, pl -> MenuSupport.act(pl, () -> {
      pk.removeBoard(c);
      return "Bestenliste entfernt.";
    }, reopen));
    gui.set(15, Text.item(Material.GOLD_BLOCK, "<gold><b>Bestenliste hier aufstellen",
        c.board == null ? "Hologramm mit den Top 10" : "Steht schon – Klick versetzt sie",
        c.board == null ? "" : "<gray>Shift-Klick: entfernen"), pl -> MenuSupport.act(pl, () -> {
          pk.setBoard(c, pl.getLocation());
          return "Bestenliste aufgestellt.";
        }, reopen));
    gui.set(16, Text.item(c.enabled ? Material.LIME_DYE : Material.GRAY_DYE,
        "<white><b>Strecke: " + (c.enabled ? "<green>offen" : "<red>geschlossen"),
        "<aqua>Klick: " + (c.enabled ? "schließen" : "öffnen")), pl -> MenuSupport.act(pl, () -> {
          pk.setEnabled(c, !c.enabled);
          return c.enabled ? "Strecke ist offen." : "Strecke ist geschlossen.";
        }, reopen));
    gui.set(20, Text.item(Material.ENDER_PEARL, "<aqua>Zum Start"), pl -> {
      pl.closeInventory();
      pk.teleportToStart(pl, c);
    });
    gui.set(22, Text.item(Material.CLOCK, "<yellow>Bestzeiten zurücksetzen", c.records.size() + " Einträge"),
        pl -> MenuSupport.confirm(pl, "Bestzeiten von " + c.name + " löschen?", x -> {
          pk.resetRecords(c);
          x.sendRichMessage(Text.PREFIX + "<green>Bestzeiten gelöscht.");
          openCourse(x, id);
        }, x -> openCourse(x, id)));
    gui.set(24, Text.item(Material.TNT, "<red><b>Strecke löschen", "Druckplatten werden entfernt"),
        pl -> MenuSupport.confirm(pl, c.name + " wirklich löschen?", x -> {
          pk.delete(c);
          x.sendRichMessage(Text.PREFIX + "<green>Strecke gelöscht.");
          openParkourAdmin(x);
        }, x -> openCourse(x, id)));
    gui.set(31, Text.item(Material.ARROW, "<gray>Zurück"), this::openParkourAdmin);
    gui.open(p);
  }
}
