package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.util.List;
import java.util.Map;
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
      Gui gui = new Gui(6, I18n.tr("moderationmenus.moderation"));
      int slot = 0;
      for (Object o : Json.arr(data.get("online"))) {
        Map<String, Object> pl = Json.obj(o);
        String name = MenuSupport.s(pl, "name");
        if (slot >= 36) {
          break;
        }
        boolean staff = Boolean.TRUE.equals(pl.get("staff"));
        gui.set(slot++, Text.item(Material.PLAYER_HEAD, (staff ? "<gold>" : "<white>") + "<b>" + Text.esc(name),
            I18n.tr("moderationmenus.auf", "s", Text.esc(MenuSupport.s(pl, "server"))),
            Boolean.TRUE.equals(pl.get("muted")) ? I18n.tr("moderationmenus.stummgeschaltet") : "",
            staff ? I18n.tr("moderationmenus.team") : "",
            "", I18n.tr("moderationmenus.klick_aktionen")), x -> openTarget(x, name));
      }
      if (slot == 0) {
        gui.set(13, Text.item(Material.PAPER, I18n.tr("moderationmenus.niemand_online")), null);
      }
      int open = data.get("openReports") instanceof Number n ? n.intValue() : 0;
      int active = Json.arr(data.get("active")).size();
      if (menus.plugin.isAdmin(p)) {
        gui.set(45, Text.item(Material.ARROW, I18n.tr("moderationmenus.zurueck")), menus.back());
      }
      gui.set(47, Text.item(Material.WRITABLE_BOOK, I18n.tr("moderationmenus.reports_offen", "value", (open > 0 ? "<gold><b>" : "<white><b>"), "open", open),
          I18n.tr("moderationmenus.meldungen_von_spielern")), this::openReports);
      gui.set(49, Text.item(Material.IRON_BARS, I18n.tr("moderationmenus.aktive_strafen", "active", active),
          I18n.tr("moderationmenus.banns_und_stummschaltungen"), I18n.tr("moderationmenus.klick_auf_einen_eintrag_hebt")), this::openActive);
      gui.set(51, Text.item(Material.SPYGLASS, I18n.tr("moderationmenus.spieler_suchen"),
          I18n.tr("moderationmenus.auch_wer_gerade_offline_ist")), pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), I18n.tr("moderationmenus.spieler_suchen_2"), "Minecraft-Name",
                "/history ", n -> {
                  if (n.matches("\\.?[A-Za-z0-9_]{1,16}")) {
                    openTarget(pl, n);
                  } else {
                    pl.sendRichMessage(Text.PREFIX + I18n.tr("moderationmenus.ungueltiger_name"));
                  }
                }));
          });
      gui.set(53, Text.item(Material.CLOCK, I18n.tr("moderationmenus.aktualisieren")), this::openModeration);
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
          online ? I18n.tr("moderationmenus.online_auf", "s", Text.esc(MenuSupport.s(data, "server"))) : I18n.tr("moderationmenus.gerade_offline"),
          staff ? I18n.tr("moderationmenus.team_nur_admins_duerfen_hier") : "",
          entries.isEmpty() ? I18n.tr("moderationmenus.bisher_keine_strafen") : I18n.tr("moderationmenus.eintraege_im_verlauf", "size", entries.size()),
          ban != null ? I18n.tr("moderationmenus.gebannt", "s", Text.esc(MenuSupport.s(ban, "remaining"))) : "",
          mute != null ? I18n.tr("moderationmenus.stumm", "s", Text.esc(MenuSupport.s(mute, "remaining"))) : ""), null);
      gui.set(10, Text.item(Material.YELLOW_DYE, I18n.tr("moderationmenus.verwarnen"), I18n.tr("moderationmenus.mit_grund_wird_ihm_angezeigt")), pl -> {
        pl.closeInventory();
        menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), I18n.tr("moderationmenus.verwarnung_fuer", "n", n), "Grund",
            "/warn " + n + " ", r -> menus.bridge().cmd(pl, "warn", n, r)));
      });
      gui.set(11, Text.item(Material.LEATHER_BOOTS, I18n.tr("moderationmenus.kicken"), online ? I18n.tr("moderationmenus.vom_netzwerk_werfen") : I18n.tr("moderationmenus.ist_offline")),
          pl -> {
            pl.closeInventory();
            menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), I18n.tr("moderationmenus.kicken_2", "n", n), I18n.tr("moderationmenus.grund_optional"),
                "/kick " + n + " ", r -> menus.bridge().cmd(pl, "kick", n, r)));
          });
      if (mute == null) {
        gui.set(12, Text.item(Material.WHITE_WOOL, I18n.tr("moderationmenus.stummschalten"), I18n.tr("moderationmenus.dauer_und_grund_waehlen")), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().punish(pl, MenuSupport.dialogs(meta), "mute", n));
        });
      } else {
        gui.set(12, Text.item(Material.LIME_DYE, I18n.tr("moderationmenus.stummschaltung_aufheben"),
            I18n.tr("moderationmenus.noch", "s", Text.esc(MenuSupport.s(mute, "remaining"))), mute.get("reason") == null ? "" : I18n.tr("moderationmenus.grund_2", "s", Text.esc(MenuSupport.s(mute, "reason")))),
            pl -> {
              menus.bridge().cmd(pl, "unmute", n);
              menus.plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      if (ban == null) {
        gui.set(13, Text.item(Material.IRON_AXE, I18n.tr("moderationmenus.bannen"), I18n.tr("moderationmenus.dauer_und_grund_waehlen")), pl -> {
          pl.closeInventory();
          menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().punish(pl, MenuSupport.dialogs(meta), "ban", n));
        });
      } else {
        gui.set(13, Text.item(Material.LIME_DYE, I18n.tr("moderationmenus.entbannen"),
            Text.esc(MenuSupport.s(ban, "remaining")), ban.get("reason") == null ? "" : I18n.tr("moderationmenus.grund_2", "s", Text.esc(MenuSupport.s(ban, "reason")))), pl -> {
              menus.bridge().cmd(pl, "unban", n);
              menus.plugin.later(() -> openTarget(pl, n), 10);
            });
      }
      gui.set(15, Text.item(Material.BOOK, I18n.tr("moderationmenus.verlauf_im_chat"), I18n.tr("moderationmenus.eintraege", "size", entries.size())), pl -> {
        pl.closeInventory();
        menus.bridge().cmd(pl, "history", n);
      });
      if (online) {
        String server = MenuSupport.s(data, "server");
        gui.set(16, Text.item(Material.ENDER_PEARL, I18n.tr("moderationmenus.hinspringen"), I18n.tr("moderationmenus.auf_2", "server", Text.esc(server))), pl -> {
          pl.closeInventory();
          menus.bridge().cmd(pl, "join", server);
        });
      }
      gui.set(22, Text.item(Material.ARROW, I18n.tr("moderationmenus.zurueck")), this::openModeration);
      gui.open(p);
    });
  }

  void openReports(Player p) {
    menus.bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, I18n.tr("moderationmenus.offene_reports"));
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
            I18n.tr("moderationmenus.von", "s", Text.esc(MenuSupport.s(r, "reporter")), "s2", Text.esc(MenuSupport.s(r, "time"))),
            r.get("server") == null ? "" : I18n.tr("moderationmenus.auf", "s", Text.esc(MenuSupport.s(r, "server"))),
            "<white>" + Text.esc(MenuSupport.s(r, "reason")), "",
            I18n.tr("moderationmenus.klick_spieler_aktionen"), I18n.tr("moderationmenus.shift_klick_erledigt")), pl -> openTarget(pl, target));
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.LIME_DYE, I18n.tr("moderationmenus.keine_offenen_reports")), null);
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("moderationmenus.zurueck")), this::openModeration);
      gui.open(p);
    });
  }

  void openActive(Player p) {
    menus.bridge().request(p, "moderation", null, data -> {
      Gui gui = new Gui(6, I18n.tr("moderationmenus.aktive_strafen_2"));
      int slot = 0;
      for (Object o : Json.arr(data.get("active"))) {
        Map<String, Object> x = Json.obj(o);
        if (slot >= 45) {
          break;
        }
        String name = MenuSupport.s(x, "name");
        boolean ban = "ban".equals(MenuSupport.s(x, "type"));
        gui.set(slot++, Text.item(ban ? Material.IRON_AXE : Material.WHITE_WOOL,
            (ban ? I18n.tr("moderationmenus.bann") : I18n.tr("moderationmenus.stumm_2")) + "<white><b>" + Text.esc(name),
            I18n.tr("moderationmenus.seit", "s", Text.esc(MenuSupport.s(x, "remaining")), "s2", Text.esc(MenuSupport.s(x, "time"))),
            I18n.tr("moderationmenus.von_2", "s", Text.esc(MenuSupport.s(x, "by"))),
            x.get("reason") == null ? "" : I18n.tr("moderationmenus.grund", "s", Text.esc(MenuSupport.s(x, "reason"))), "",
            I18n.tr("moderationmenus.klick_aufheben")), pl -> {
              menus.bridge().cmd(pl, ban ? "unban" : "unmute", name);
              menus.plugin.later(() -> openActive(pl), 10);
            });
      }
      if (slot == 0) {
        gui.set(22, Text.item(Material.LIME_DYE, I18n.tr("moderationmenus.keine_aktiven_strafen")), null);
      }
      gui.set(45, Text.item(Material.ARROW, I18n.tr("moderationmenus.zurueck")), this::openModeration);
      gui.open(p);
    });
  }
}
