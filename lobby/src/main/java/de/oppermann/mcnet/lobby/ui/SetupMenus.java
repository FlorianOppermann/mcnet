package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.lobby.LobbyConfig;
import java.util.List;
import java.util.Map;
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
      Gui gui = new Gui(3, I18n.tr("setupmenus.einrichtung", "done", done, "total", total));
      gui.set(4, Text.item(done == total ? Material.NETHER_STAR : Material.WRITABLE_BOOK,
          I18n.tr("setupmenus.willkommen_bei_mcnet"),
          done == total ? I18n.tr("setupmenus.alles_eingerichtet_viel_spass") : I18n.tr("setupmenus.vier_kurze_schritte_jederzeit_unterbrechbar"),
          I18n.tr("setupmenus.den_gleichen_stand_gibt_es")), null);
      String[][] steps = {
          {"server", "1", I18n.tr("setupmenus.ersten_server_anlegen"), I18n.tr("setupmenus.typ_version_ram_danach_direkt")},
          {"rules", "2", I18n.tr("setupmenus.regeln_grenzen"), I18n.tr("setupmenus.whitelist_admins_wer_server_anlegen")},
          {"lobby", "3", I18n.tr("setupmenus.lobby_gestalten"), I18n.tr("setupmenus.spawn_npcs_portale_zu_deinen")},
          {"extras", "4", I18n.tr("setupmenus.extras_verbinden"), I18n.tr("setupmenus.dashboard_discord_bedrock_live_karte")}};
      Material[] icons = {Material.GRASS_BLOCK, Material.COMPARATOR, Material.SUNFLOWER, Material.ENDER_EYE};
      int[] slots = {10, 12, 14, 16};
      for (int i = 0; i < steps.length; i++) {
        String[] st = steps[i];
        boolean ok = MenuSupport.stepDone(data, st[0]);
        gui.set(slots[i], Text.item(ok ? Material.LIME_DYE : icons[i],
            (ok ? "<green>✔ " : "<yellow>" + st[1] + ". ") + "<b>" + st[2], st[3], "",
            ok ? I18n.tr("setupmenus.erledigt_klick_nochmal_ansehen") : I18n.tr("setupmenus.klick_los_geht_s")), pl -> {
              switch (st[0]) {
                case "server" -> setupServer(pl, data);
                case "rules" -> openSetupRules(pl);
                case "lobby" -> openSetupLobby(pl);
                default -> openSetupExtras(pl);
              }
            });
      }
      gui.set(22, Text.item(Material.BARRIER, I18n.tr("setupmenus.spaeter"), I18n.tr("setupmenus.weiter_mit_mc_setup")), Player::closeInventory);
      gui.set(26, Text.item(Material.GRAY_DYE, I18n.tr("setupmenus.nicht_mehr_anzeigen"),
          I18n.tr("setupmenus.zurueckholen_mit_mc_setup_show")), pl -> setupOp(pl, "dismiss", null, () -> {
            pl.closeInventory();
            pl.sendRichMessage(Text.PREFIX + I18n.tr("setupmenus.einrichtung_ausgeblendet_zurueck_mit_mc"));
          }));
      gui.open(p);
    });
  }

  private void setupServer(Player p, Map<String, Object> data) {
    List<?> servers = (List<?>) data.getOrDefault("servers", List.of());
    if (servers.isEmpty()) {
      p.closeInventory();
      p.sendRichMessage(Text.PREFIX + I18n.tr("setupmenus.tipp_paper_latest_ist_guter"));
      menus.plugin.withMeta(p, meta -> menus.plugin.dialogs().createServer(p, meta));
      return;
    }
    Gui gui = new Gui(3, I18n.tr("setupmenus.1_erster_server"));
    gui.set(11, Text.item(Material.LIME_DYE, I18n.tr("setupmenus.du_hast_schon_server"),
        servers.stream().map(String::valueOf).limit(6).map(n -> "<white>" + n).toArray(String[]::new)), null);
    gui.set(13, Text.item(Material.GRASS_BLOCK, I18n.tr("setupmenus.weiteren_server_anlegen")), pl -> {
      pl.closeInventory();
      menus.plugin.withMeta(pl, meta -> menus.plugin.dialogs().createServer(pl, meta));
    });
    gui.set(15, Text.item(Material.COMPASS, I18n.tr("setupmenus.server_ansehen"), I18n.tr("setupmenus.starten_beitreten_verwalten")), menus.serverMenus::openServers);
    gui.set(22, Text.item(Material.ARROW, I18n.tr("setupmenus.zurueck")), this::openSetup);
    gui.open(p);
  }

  @SuppressWarnings("unchecked")
  private void openSetupRules(Player p) {
    menus.plugin.withMeta(p, meta -> menus.bridge().request(p, "setup", null, data -> {
      Map<String, Object> r = data.get("rules") instanceof Map<?, ?> m ? (Map<String, Object>) (Map<?, ?>) m : Map.of();
      boolean wl = Boolean.TRUE.equals(r.get("whitelist"));
      Gui gui = new Gui(3, I18n.tr("setupmenus.2_regeln_grenzen"));
      gui.set(10, Text.item(wl ? Material.IRON_DOOR : Material.OAK_DOOR,
          I18n.tr("setupmenus.whitelist", "value", (wl ? I18n.tr("setupmenus.an") : I18n.tr("setupmenus.aus"))),
          wl ? I18n.tr("setupmenus.nur_eingetragene_spieler_kommen_rein") : I18n.tr("setupmenus.jeder_mit_adresse_kann_joinen"),
          "", I18n.tr("setupmenus.klick_umschalten")), pl -> {
            menus.bridge().cmd(pl, "whitelist", wl ? "off" : "on");
            menus.plugin.later(() -> openSetupRules(pl), 10);
          });
      gui.set(11, Text.item(Material.PLAYER_HEAD, I18n.tr("setupmenus.spieler_admins"),
          I18n.tr("setupmenus.whitelist_eintraege_weitere_admins_op")), menus::openPlayers);
      gui.set(12, Text.item(Material.EMERALD, I18n.tr("setupmenus.eigene_server_fuer_spieler"),
          I18n.tr("setupmenus.freigeschaltet", "s", MenuSupport.s(r, "creators")),
          I18n.tr("setupmenus.je_spieler_server_a", "s", MenuSupport.s(r, "playerServers"), "s2", MenuSupport.s(r, "playerRam")),
          "", I18n.tr("setupmenus.klick_spieler_freischalten")), pl -> {
            pl.closeInventory();
            menus.plugin.dialogs().prompt(pl, MenuSupport.dialogs(meta), I18n.tr("setupmenus.spieler_freischalten"),
                I18n.tr("setupmenus.spielername_darf_dann_eigene_server"), "/mc creators add ",
                name -> menus.bridge().cmd(pl, "creators", "add", name));
          });
      gui.set(14, Text.item(Material.REDSTONE, I18n.tr("setupmenus.grenzen_schlafmodus"),
          I18n.tr("setupmenus.gleichzeitig_ram_max", "s", MenuSupport.s(r, "maxrunning"), "s2", MenuSupport.s(r, "defaultram"), "s3", MenuSupport.s(r, "maxram")),
          I18n.tr("setupmenus.schlafen_nach_min_ohne_spieler", "s", MenuSupport.s(r, "idle")),
          "", I18n.tr("setupmenus.klick_aendern")), menus::openSettings);
      gui.set(16, Text.item(Material.LIME_DYE, I18n.tr("setupmenus.fertig"), I18n.tr("setupmenus.schritt_abhaken")),
          pl -> setupOp(pl, "done", "rules", () -> openSetup(pl)));
      gui.set(22, Text.item(Material.ARROW, I18n.tr("setupmenus.zurueck")), this::openSetup);
      gui.open(p);
    }));
  }

  private void openSetupLobby(Player p) {
    LobbyConfig cfg = menus.plugin.config();
    Gui gui = new Gui(3, I18n.tr("setupmenus.3_lobby_gestalten"));
    gui.set(10, Text.item(Material.RECOVERY_COMPASS, I18n.tr("setupmenus.spawn_hier_setzen"),
        I18n.tr("setupmenus.hier_landen_alle_beim_betreten")), pl -> {
          cfg.setSpawn(pl.getLocation());
          pl.sendRichMessage(Text.PREFIX + I18n.tr("setupmenus.spawn_gesetzt"));
        });
    gui.set(11, Text.item(Material.ARMOR_STAND, I18n.tr("setupmenus.npc_hier_aufstellen"),
        I18n.tr("setupmenus.rechtsklick_auf_den_npc_bringt")), pl -> {
          pl.closeInventory();
          menus.objectMenus.withTargets(pl, (dialogs, targets) -> menus.plugin.dialogs().createNpc(pl, dialogs, targets));
        });
    gui.set(12, Text.item(Material.END_PORTAL_FRAME, I18n.tr("setupmenus.portale_npcs_orte"),
        I18n.tr("setupmenus.portal_bauen_ecke_1_ecke")), menus.objectMenus::openObjects);
    boolean building = menus.plugin.isBuilder(p);
    gui.set(14, Text.item(Material.BRICKS, I18n.tr("setupmenus.baumodus", "value", (building ? I18n.tr("setupmenus.an") : I18n.tr("setupmenus.aus"))),
        I18n.tr("setupmenus.kreativ_und_schutz_aus_nur")), pl -> {
          menus.plugin.toggleBuild(pl);
          openSetupLobby(pl);
        });
    gui.set(15, Text.item(Material.OAK_SIGN, I18n.tr("setupmenus.text_in_serverliste"),
        I18n.tr("setupmenus.motd_und_weitere_einstellungen")), menus::openSettings);
    gui.set(16, Text.item(Material.LIME_DYE, I18n.tr("setupmenus.fertig"), I18n.tr("setupmenus.schritt_abhaken")),
        pl -> setupOp(pl, "done", "lobby", () -> openSetup(pl)));
    gui.set(22, Text.item(Material.ARROW, I18n.tr("setupmenus.zurueck")), this::openSetup);
    gui.open(p);
  }

  private void openSetupExtras(Player p) {
    menus.bridge().request(p, "setup", null, data -> {
      Map<String, Object> dash = MenuSupport.extra(data, "dashboard");
      boolean dashOk = Boolean.TRUE.equals(dash.get("ok"));
      boolean discordOk = Boolean.TRUE.equals(MenuSupport.extra(data, "discord").get("ok"));
      boolean bedrockOk = Boolean.TRUE.equals(MenuSupport.extra(data, "bedrock").get("ok"));
      boolean mapOk = Boolean.TRUE.equals(MenuSupport.extra(data, "map").get("ok"));
      Gui gui = new Gui(3, I18n.tr("setupmenus.4_extras"));
      gui.set(10, Text.item(dashOk ? Material.LIME_DYE : Material.PAPER,
          I18n.tr("setupmenus.web_dashboard", "value", (dashOk ? "<green>✔ " : "<yellow>")),
          dashOk ? I18n.tr("setupmenus.klick_code_fuer_dein_konto") : I18n.tr("setupmenus.auf_dem_server_einmal_ausfuehren"),
          dashOk ? "" : I18n.tr("setupmenus.sudo_mcnet_dashboard")), pl -> {
            pl.closeInventory();
            if (dashOk) {
              menus.bridge().cmd(pl, "web");
            } else {
              pl.sendRichMessage(Text.PREFIX + I18n.tr("setupmenus.dashboard_einrichten_auf_dem_server"));
            }
          });
      gui.set(12, Text.item(discordOk ? Material.LIME_DYE : Material.BELL,
          I18n.tr("setupmenus.discord", "value", (discordOk ? "<green>✔ " : "<yellow>")),
          discordOk ? I18n.tr("setupmenus.bot_ist_verbunden") : I18n.tr("setupmenus.chat_bruecke_meldungen_befehle"), "", I18n.tr("setupmenus.klick_anleitung")), pl -> {
            pl.closeInventory();
            pl.sendRichMessage(Text.PREFIX + I18n.tr("setupmenus.discord_bot_anleitung_oeffnen_token"));
          });
      gui.set(14, Text.item(bedrockOk ? Material.LIME_DYE : Material.PRISMARINE_SHARD,
          I18n.tr("setupmenus.bedrock_crossplay", "value", (bedrockOk ? "<green>✔ " : "<yellow>")),
          bedrockOk ? I18n.tr("setupmenus.geyser_ist_installiert") : I18n.tr("setupmenus.handy_konsole_spielen_mit_auf"),
          bedrockOk ? "" : I18n.tr("setupmenus.sudo_mcnet_bedrock")), null);
      gui.set(16, Text.item(mapOk ? Material.LIME_DYE : Material.FILLED_MAP,
          I18n.tr("setupmenus.live_karte", "value", (mapOk ? "<green>✔ " : "<yellow>")),
          I18n.tr("setupmenus.karte_im_browser_pro_server"), "", I18n.tr("setupmenus.klick_ausschalten")), menus::openLiveMaps);
      gui.set(22, Text.item(Material.ARROW, I18n.tr("setupmenus.zurueck")), this::openSetup);
      gui.set(26, Text.item(Material.LIME_DYE, I18n.tr("setupmenus.fertig"), I18n.tr("setupmenus.schritt_abhaken")),
          pl -> setupOp(pl, "done", "extras", () -> openSetup(pl)));
      gui.open(p);
    });
  }
}
