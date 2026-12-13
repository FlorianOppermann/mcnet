package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;

/** Moderations-Menüs: Spieler bestrafen, Meldungen, aktive Strafen. */
final class ModerationMenus {

  private final Menus menus;

  ModerationMenus(Menus menus) {
    this.menus = menus;
  }

  void openModeration(Player p) {
    menus.bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Moderation");
      int slot = 0;
      for (Object o : Json.arr(data.get("online"))) {
        Map<String, Object> pl = Json.obj(o);
        String name = MenuSupport.s(pl, "name");
        if (slot >= 36) {
          break;
        }
        boolean staff = Boolean.TRUE.equals(pl.get("staff"));
        gui.set(slot++, Text.item(Material.PLAYER_HEAD, (staff ? "<gold>" : "<white>") + "<b>" + Text.esc(name),
            "Auf: <white>" + Text.esc(MenuSupport.s(pl, "server")),
            Boolean.TRUE.equals(pl.get("muted")) ? "<red>stummgeschaltet" : "",
            staff ? "<gold>Team" : "",
            "", "<aqua>Klick: Aktionen"), x -> openTarget(x, name));
      }
      if (slot == 0) {
        gui.set(13, Text.item(Material.PAPER, "<gray>Niemand online"), null);
      }
      int open = data.get("openReports") instanceof Number n ? n.intValue() : 0;
      int active = Json.arr(data.get("active")).size();
      if (menus.plugin.isAdmin(p)) {
        gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), menus.back());
      }
      gui.set(47, Text.item(Material.WRITABLE_BOOK, (open > 0 ? "<gold><b>" : "<white><b>") + "Reports (" + open + " offen)",
          "Meldungen von Spielern"), this::openReports);
      gui.set(49, Text.item(Material.IRON_BARS, "<white><b>Aktive Strafen (" + active + ")",
          "Banns und Stummschaltungen", "Klick auf einen Eintrag hebt ihn auf"), this::openActive);
      gui.set(51, Text.item(Material.SPYGLASS, "<white><b>Spieler suchen",
          "Auch wer gerade offline ist"), pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), "Spieler suchen", "Minecraft-Name",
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
    menus.bridge().request(p, "history", Map.of("name", name), data -> {
      String n = MenuSupport.s(data, "name");
      boolean online = Boolean.TRUE.equals(data.get("online"));
      boolean staff = Boolean.TRUE.equals(data.get("staff"));
      Map<String, Object> ban = data.get("ban") == null ? null : Json.obj(data.get("ban"));
      Map<String, Object> mute = data.get("mute") == null ? null : Json.obj(data.get("mute"));
      List<Object> entries = Json.arr(data.get("entries"));
      Gui gui = new Gui(3, "<gold>" + Text.esc(n) + (online ? " <green>●" : " <dark_gray>○"));
      gui.set(4, Text.item(Material.PLAYER_HEAD, "<white><b>" + Text.esc(n),
          online ? "Online auf <white>" + Text.esc(MenuSupport.s(data, "server")) : "Gerade offline",
          staff ? "<gold>Team – nur Admins dürfen hier strafen" : "",
          entries.isEmpty() ? "<green>Bisher keine Strafen" : "<yellow>" + entries.size() + " Einträge im Verlauf",
          ban != null ? "<red>Gebannt (" + Text.esc(MenuSupport.s(ban, "remaining")) + ")" : "",
          mute != null ? "<red>Stumm (" + Text.esc(MenuSupport.s(mute, "remaining")) + ")" : ""), null);
      gui.set(10, Text.item(Material.YELLOW_DYE, "<yellow><b>Verwarnen", "Mit Grund – wird ihm angezeigt"), pl -> {
        pl.closeInventory();
        menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), "Verwarnung für " + n, "Grund",
            "/warn " + n + " ", r -> menus.bridge().cmd(pl, "warn", n, r)));
      });
      gui.set(11, Text.item(Material.LEATHER_BOOTS, "<gold><b>Kicken", online ? "Vom Netzwerk werfen" : "<red>ist offline"),
          pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), n + " kicken", "Grund (optional)",
                "/kick " + n + " ", r -> menus.bridge().cmd(pl, "kick", n, r)));
          });
      if (mute == null) {
        gui.set(12, Text.item(Material.WHITE_WOOL, "<white><b>Stummschalten", "Dauer und Grund wählen"), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().punish(pl, MenuSupport.dialogs(meta), "mute", n));
        });
      } else {
        gui.set(12, Text.item(Material.LIME_DYE, "<green><b>Stummschaltung aufheben",
            "Noch " + Text.esc(MenuSupport.s(mute, "remaining")), mute.get("reason") == null ? "" : "Grund: " + Text.esc(MenuSupport.s(mute, "reason"))),
            pl -> {
              menus.bridge().cmd(pl, "unmute", n);
              menus.plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      if (ban == null) {
        gui.set(13, Text.item(Material.IRON_AXE, "<red><b>Bannen", "Dauer und Grund wählen"), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().punish(pl, MenuSupport.dialogs(meta), "ban", n));
        });
      } else {
        gui.set(13, Text.item(Material.LIME_DYE, "<green><b>Entbannen",
            Text.esc(MenuSupport.s(ban, "remaining")), ban.get("reason") == null ? "" : "Grund: " + Text.esc(MenuSupport.s(ban, "reason"))), pl -> {
              menus.bridge().cmd(pl, "unban", n);
              menus.plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      gui.set(15, Text.item(Material.BOOK, "<aqua><b>Verlauf im Chat", entries.size() + " Einträge"), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "history", n);
      });
      if (online) {
        String server = MenuSupport.s(data, "server");
        gui.set(16, Text.item(Material.ENDER_PEARL, "<aqua><b>Hinspringen", "Auf " + Text.esc(server)), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "join", server);
        });
      }
      gui.set(22, Text.item(Material.ARROW, "<gray>Zurück"), this::openModeration);
      gui.open(p);
    });
  }

  void openReports(Player p) {
    menus.bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Offene Reports");
      int slot = 0;
      for (Object o : Json.arr(data.get("reports"))) {
        Map<String, Object> r = Json.obj(o);
        if (slot >= 45) {
          break;
        }
        String id = String.valueOf(((Number) r.get("id")).intValue());
        String target = MenuSupport.s(r, "target");
        gui.shift(slot, pl -> {
          menus.bridge().cmd(pl, "reports", "close", id);
          menus.plugin.later(() -> openReports(pl), 10);
        });
        gui.set(slot++, Text.item(Material.PAPER, "<gold>#" + id + " <white>" + Text.esc(target),
            "Von: <white>" + Text.esc(MenuSupport.s(r, "reporter")) + " <gray>· " + Text.esc(MenuSupport.s(r, "time")),
            r.get("server") == null ? "" : "Auf: <white>" + Text.esc(MenuSupport.s(r, "server")),
            "<white>" + Text.esc(MenuSupport.s(r, "reason")), "",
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
    menus.bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, "<gold>Aktive Strafen");
      int slot = 0;
      for (Object o : Json.arr(data.get("active"))) {
        Map<String, Object> x = Json.obj(o);
        if (slot >= 45) {
          break;
        }
        String name = MenuSupport.s(x, "name");
        boolean ban = "ban".equals(MenuSupport.s(x, "type"));
        gui.set(slot++, Text.item(ban ? Material.IRON_AXE : Material.WHITE_WOOL,
            (ban ? "<red>Bann: " : "<white>Stumm: ") + "<white><b>" + Text.esc(name),
            Text.esc(MenuSupport.s(x, "remaining")) + " <gray>· seit " + Text.esc(MenuSupport.s(x, "time")),
            "Von: <white>" + Text.esc(MenuSupport.s(x, "by")),
            x.get("reason") == null ? "" : "Grund: <white>" + Text.esc(MenuSupport.s(x, "reason")), "",
            "<green>Klick: aufheben"), pl -> {
              menus.bridge().cmd(pl, ban ? "unban" : "unmute", name);
              menus.plugin.later(() -> openActive(pl), 10);
            });
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.LIME_DYE, "<green>Keine aktiven Strafen"), null);
      }
      gui.set(45, Text.item(Material.ARROW, "<gray>Zurück"), this::openModeration);
      gui.open(p);
    });
  }
}
