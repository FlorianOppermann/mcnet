package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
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
    l.add("<gold><b>mcnet</b></gold> <gray>– Server on the go</gray>");
    l.add(cmd("/mc list", "alle Server anzeigen"));
    l.add(cmd("/mc join <name>", "beitreten (startet den Server bei Bedarf)"));
    l.add(cmd("/mc info <name>", "Details"));
    l.add(cmd("/mc modpack <name>", "Link zum Client-Pack eines Mod-Servers"));
    l.add(cmd("/lobby", "zurück in die Lobby"));
    l.add(cmd("/msg <spieler> <text>", "private Nachricht im ganzen Netzwerk, Antwort mit /r"));
    l.add(cmd("/find <spieler>", "auf welchem Server ist jemand?"));
    l.add(cmd("/chat local|global", "Netzwerk-Chat für dich aus-/einblenden"));
    l.add(cmd("/mc link", "Discord-Account verknüpfen (für !-Befehle)"));
    l.add(cmd("/party invite <spieler>", "Gruppe, die dir auf jeden Server folgt (/pc = Party-Chat)"));
    l.add(cmd("/invite <spieler>", "auf deinen aktuellen Server einladen"));
    l.add(cmd("/stats [spieler]", "Spielzeit, Kills, Blöcke, Strecke, Fortschritte"));
    l.add(cmd("/stats top <wert> [server] [woche]", "Rangliste, z. B. /stats top kills woche"));
    l.add(cmd("/report <spieler> <grund>", "jemanden beim Team melden"));
    l.add(cmd("/map [hide|show]", "Link zur Live-Karte"));
    if (src instanceof Player cp && mc.state.isCreator(cp.getUsername())) {
      l.add(cmd("/mc create <name> paper", "eigenen Server erstellen (max. " + mc.state.playerServers() + " × "
          + Settings.formatRam(mc.state.playerRamMb()) + ")"));
      l.add(cmd("/mc access <server> [open|private|add|remove]", "wer auf deinen Server darf"));
    }
    if (mc.isStaff(src)) {
      l.add("<gold>Moderation</gold>");
      l.add(cmd("/ban <spieler> [3d|dauerhaft] [grund]", "aus dem Netzwerk bannen (/unban)"));
      l.add(cmd("/mute <spieler> [2h] [grund]", "stummschalten (/unmute)"));
      l.add(cmd("/kick <spieler> [grund]", "rauswerfen"));
      l.add(cmd("/warn <spieler> <grund>", "verwarnen"));
      l.add(cmd("/history <spieler>", "bisherige Strafen"));
      l.add(cmd("/reports", "offene Reports"));
    }
    if (mc.isAdmin(src)) {
      l.add("<gold>Admin</gold>");
      l.add(cmd("/mc setup", "Einrichtungs-Assistent"));
      l.add(cmd("/mc maintenance [server] on|off [18:00|2h] [grund]", "Wartungsmodus"));
      l.add(cmd("/mc team [add|remove] <spieler>", "Moderatoren"));
      l.add(cmd("/mc log [suche]", "Protokoll: wer hat was gemacht"));
      l.add(cmd("/mc livemap [server on|off|render]", "Live-Karte pro Server"));
      l.add(cmd("/mc create <name> <typ> [version] [optionen]", "neuen Server erstellen"));
      l.add("<dark_gray>   z. B. </dark_gray><white>/mc create skyblock paper 1.21.4 ram=3G</white>");
      l.add(cmd("/mc types", "Typen & Optionen"));
      l.add(cmd("/mc start|stop <name>", "starten / stoppen"));
      l.add(cmd("/mc logs <name> [zeilen]", "letzte Logzeilen"));
      l.add(cmd("/mc delete <name> confirm", "Server samt Welt löschen"));
      l.add(cmd("/mc wizard", "Server per Klick zusammenstellen"));
      l.add(cmd("/mc whitelist [on|off|add|remove|list]", "Whitelist fürs Netzwerk"));
      l.add(cmd("/mc admins [add|remove|list]", "Admins verwalten"));
      l.add(cmd("/mc settings", "Limits anzeigen, ändern mit /mc set <key> <wert>"));
      l.add(cmd("/mc op <server> <spieler>", "OP auf einem Server vergeben"));
      l.add(cmd("/mc motd <text|reset>", "Server-Liste-Text (MiniMessage)"));
      l.add(cmd("/mc chat on|off <server>", "Server in den Netzwerk-Chat ein-/ausklinken"));
      l.add(cmd("/mc discord [reload|test]", "Discord-Anbindung"));
      l.add(cmd("/mc template [list|save|create|delete]", "Vorlagen"));
      l.add(cmd("/mc clone <quelle> <neu>", "Server samt Welt kopieren"));
      l.add(cmd("/mc reset <server> confirm", "Welt zurücksetzen (Map/Vorlage/neu)"));
      l.add(cmd("/mc map <server> <link>", "neue Map für einen Server"));
      l.add(cmd("/mc plugins <server> [search|add|remove]", "Plugins/Mods von Modrinth"));
      l.add(cmd("/mc web", "Code fürs Web-Dashboard"));
      l.add(cmd("/mc nodes [reload|wake <knoten>]", "Knoten (Hetzner, Homelab)"));
      l.add(cmd("/mc move <server> <knoten>", "Server samt Welt umziehen"));
      l.add(cmd("/mc update [server]", "Updates prüfen bzw. einspielen"));
      l.add(cmd("/mc creators [add|remove|limit]", "wer eigene Server erstellen darf"));
      l.add(cmd("/mc access <server> …", "Zugang zu Spieler-Servern"));
      l.add(cmd("/mc restart <server> [sek]", "Neustart mit Countdown"));
      l.add(cmd("/mc always <server> on|off", "Server immer an lassen"));
      l.add(cmd("/mc pregen <server> [stop]", "Stand der Chunk-Vorgenerierung / abbrechen"));
      l.add(cmd("/mc backup <server> [list|restore <nr>|auto on|off]", "Backup jetzt / auflisten / einspielen"));
      l.add(cmd("/mc backups [schedule <zeit>|node <knoten>|now]", "Backup-Zeitplan und -Ort"));
      l.add(cmd("/mc stats public on|off", "öffentliche Statistik-Seite (Karten-Port, /stats/)"));
      l.add(cmd("/mc packs [<server> [on|off <paket>]]", "Plugin-/Mod-Pakete an- und ausschalten"));
    }
    CommandSupport.send(src, l);
  }

  private static String cmd(String c, String d) {
    String suggest = c.replaceAll(" [<\\[].*$", " ").replace("|stop", "").replace("|reset", "");
    return " <click:suggest_command:'" + suggest + "'><aqua>" + Msg.esc(c) + "</aqua></click>"
        + " <dark_gray>–</dark_gray> <gray>" + d + "</gray>";
  }
}
