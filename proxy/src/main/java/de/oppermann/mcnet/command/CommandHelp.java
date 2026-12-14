package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.util.Msg;
import java.util.ArrayList;
import java.util.List;

/** Die Hilfe zu /mc: zeigt nur, was der Spieler auch darf. */
final class CommandHelp {

  private final McCommand mc;

  CommandHelp(McCommand mc) {
    this.mc = mc;
  }

  void help(CommandSource src) {
    List<String> l = new ArrayList<>();
    l.add(I18n.tr("commandhelp.mcnet_server_on_the_go"));
    l.add(cmd("/mc list", I18n.tr("commandhelp.alle_server_anzeigen")));
    l.add(cmd(I18n.tr("commandhelp.mc_join"), I18n.tr("commandhelp.beitreten_startet_den_server_bei")));
    l.add(cmd(I18n.tr("commandhelp.mc_info"), "Details"));
    l.add(cmd(I18n.tr("commandhelp.mc_modpack"), I18n.tr("commandhelp.link_zum_client_pack_eines")));
    l.add(cmd("/lobby", I18n.tr("commandhelp.zurueck_in_lobby")));
    l.add(cmd(I18n.tr("commandhelp.msg"), I18n.tr("commandhelp.private_nachricht_im_ganzen_netzwerk")));
    l.add(cmd(I18n.tr("commandhelp.find"), I18n.tr("commandhelp.auf_welchem_server_ist_jemand")));
    l.add(cmd("/chat local|global", I18n.tr("commandhelp.netzwerk_chat_fuer_dich_aus")));
    l.add(cmd("/mc link", I18n.tr("commandhelp.discord_account_verknuepfen_fuer_befehle")));
    l.add(cmd(I18n.tr("commandhelp.party_invite"), I18n.tr("commandhelp.gruppe_dir_auf_jeden_server")));
    l.add(cmd(I18n.tr("commandhelp.invite"), I18n.tr("commandhelp.auf_deinen_aktuellen_server_einladen")));
    l.add(cmd(I18n.tr("commandhelp.stats_spieler"), I18n.tr("commandhelp.spielzeit_kills_bloecke_strecke_fortschritte")));
    l.add(cmd(I18n.tr("commandhelp.stats_top_server_woche"), I18n.tr("commandhelp.rangliste_z_b_stats_top")));
    l.add(cmd(I18n.tr("commandhelp.report"), "jemanden beim Team melden"));
    l.add(cmd("/map [hide|show]", I18n.tr("commandhelp.link_zur_live_karte")));
    if (src instanceof Player cp && mc.state.isCreator(cp.getUsername())) {
      l.add(cmd(I18n.tr("commandhelp.mc_create_paper"), I18n.tr("commandhelp.eigenen_server_erstellen_max", "playerServers", mc.state.playerServers(), "formatRam", Settings.formatRam(mc.state.playerRamMb()))));
      l.add(cmd(I18n.tr("commandhelp.mc_access_open_private_add"), I18n.tr("commandhelp.wer_auf_deinen_server_darf")));
    }
    if (mc.isStaff(src)) {
      l.add(I18n.tr("commandhelp.moderation"));
      l.add(cmd(I18n.tr("commandhelp.ban_3d_dauerhaft_grund"), I18n.tr("commandhelp.aus_dem_netzwerk_bannen_unban")));
      l.add(cmd(I18n.tr("commandhelp.mute_2h_grund"), "stummschalten (/unmute)"));
      l.add(cmd(I18n.tr("commandhelp.kick_grund"), "rauswerfen"));
      l.add(cmd(I18n.tr("commandhelp.warn"), "verwarnen"));
      l.add(cmd(I18n.tr("commandhelp.history"), "bisherige Strafen"));
      l.add(cmd("/reports", "offene Reports"));
    }
    if (mc.isAdmin(src)) {
      l.add(I18n.tr("commandhelp.admin"));
      l.add(cmd("/mc setup", "Einrichtungs-Assistent"));
      l.add(cmd(I18n.tr("commandhelp.mc_maintenance_server_on_off"), "Wartungsmodus"));
      l.add(cmd(I18n.tr("commandhelp.mc_team_add_remove"), "Moderatoren"));
      l.add(cmd("/mc log [suche]", I18n.tr("commandhelp.protokoll_wer_hat_was_gemacht")));
      l.add(cmd(I18n.tr("commandhelp.mc_livemap_server_on_off"), I18n.tr("commandhelp.live_karte_pro_server")));
      l.add(cmd(I18n.tr("commandhelp.mc_create_version_optionen"), I18n.tr("commandhelp.neuen_server_erstellen")));
      l.add(I18n.tr("commandhelp.z_b_mc_create_skyblock"));
      l.add(cmd("/mc types", "Typen & Optionen"));
      l.add(cmd(I18n.tr("commandhelp.mc_start_stop"), I18n.tr("commandhelp.starten_stoppen")));
      l.add(cmd(I18n.tr("commandhelp.mc_logs_zeilen"), "letzte Logzeilen"));
      l.add(cmd(I18n.tr("commandhelp.mc_delete_confirm"), I18n.tr("commandhelp.server_samt_welt_loeschen")));
      l.add(cmd("/mc wizard", I18n.tr("commandhelp.server_per_klick_zusammenstellen")));
      l.add(cmd("/mc whitelist [on|off|add|remove|list]", I18n.tr("commandhelp.whitelist_fuers_netzwerk")));
      l.add(cmd("/mc admins [add|remove|list]", "Admins verwalten"));
      l.add(cmd("/mc settings", I18n.tr("commandhelp.limits_anzeigen_aendern_mit_mc")));
      l.add(cmd(I18n.tr("commandhelp.mc_op"), I18n.tr("commandhelp.op_auf_einem_server_vergeben")));
      l.add(cmd(I18n.tr("commandhelp.mc_motd"), I18n.tr("commandhelp.server_liste_text_minimessage")));
      l.add(cmd(I18n.tr("commandhelp.mc_chat_on_off"), I18n.tr("commandhelp.server_in_den_netzwerk_chat")));
      l.add(cmd("/mc discord [reload|test]", "Discord-Anbindung"));
      l.add(cmd("/mc template [list|save|create|delete]", "Vorlagen"));
      l.add(cmd(I18n.tr("commandhelp.mc_clone"), I18n.tr("commandhelp.server_samt_welt_kopieren")));
      l.add(cmd(I18n.tr("commandhelp.mc_reset_confirm"), I18n.tr("commandhelp.welt_zuruecksetzen_map_vorlage_neu")));
      l.add(cmd(I18n.tr("commandhelp.mc_map"), I18n.tr("commandhelp.neue_map_fuer_einen_server")));
      l.add(cmd(I18n.tr("commandhelp.mc_plugins_search_add_remove"), I18n.tr("commandhelp.plugins_mods_von_modrinth")));
      l.add(cmd("/mc web", I18n.tr("commandhelp.code_fuers_web_dashboard")));
      l.add(cmd(I18n.tr("commandhelp.mc_nodes_reload_wake"), I18n.tr("commandhelp.knoten_hetzner_homelab")));
      l.add(cmd(I18n.tr("commandhelp.mc_move"), I18n.tr("commandhelp.server_samt_welt_umziehen")));
      l.add(cmd(I18n.tr("commandhelp.mc_update_server"), I18n.tr("commandhelp.updates_pruefen_bzw_einspielen")));
      l.add(cmd("/mc creators [add|remove|limit]", I18n.tr("commandhelp.wer_eigene_server_erstellen_darf")));
      l.add(cmd(I18n.tr("commandhelp.mc_access"), I18n.tr("commandhelp.zugang_zu_spieler_servern")));
      l.add(cmd(I18n.tr("commandhelp.mc_restart_sek"), I18n.tr("commandhelp.neustart_mit_countdown")));
      l.add(cmd(I18n.tr("commandhelp.mc_always_on_off"), I18n.tr("commandhelp.server_immer_an_lassen")));
      l.add(cmd(I18n.tr("commandhelp.mc_pregen_stop"), I18n.tr("commandhelp.stand_chunk_vorgenerierung_abbrechen")));
      l.add(cmd(I18n.tr("commandhelp.mc_backup_list_restore_auto"), I18n.tr("commandhelp.backup_jetzt_auflisten_einspielen")));
      l.add(cmd(I18n.tr("commandhelp.mc_backups_schedule_node_now"), "Backup-Zeitplan und -Ort"));
      l.add(cmd("/mc stats public on|off", I18n.tr("commandhelp.oeffentliche_statistik_seite_karten_port")));
      l.add(cmd(I18n.tr("commandhelp.mc_packs_on_off"), I18n.tr("commandhelp.plugin_mod_pakete_an_und")));
    }
    CommandSupport.send(src, l);
  }

  private static String cmd(String c, String d) {
    String suggest = c.replaceAll(" [<\\[].*$", " ").replace("|stop", "").replace("|reset", "");
    return " <click:suggest_command:'" + suggest + "'><aqua>" + Msg.esc(c) + "</aqua></click>"
        + " <dark_gray>–</dark_gray> <gray>" + d + "</gray>";
  }
}
