package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** /mc backup und /mc backups: Sicherungen anlegen, auflisten, zurückspielen, Zeitplan und Backup-Knoten. */
final class BackupCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;

  BackupCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  private BackupService backupsOrFail() {
    BackupService b = mgr.backups();
    if (b == null) {
      throw new UserException("Backups sind noch nicht bereit.");
    }
    return b;
  }

  private static final java.time.format.DateTimeFormatter BACKUP_TIME =
      java.time.format.DateTimeFormatter.ofPattern("dd.MM. HH:mm");

  String backupLabel(BackupService.Entry e) {
    String when = java.time.Instant.ofEpochMilli(e.time()).atZone(java.time.ZoneId.of(mgr.settings().timezone()))
        .format(BACKUP_TIME);
    String kind = switch (e.kind()) {
      case "auto" -> "automatisch";
      case "manual" -> "manuell";
      default -> "vor Wiederherstellung";
    };
    return when + " · " + kind + " · " + BackupService.size(e.size()) + " · " + e.node();
  }

  /** /mc backup &lt;server&gt; [list|restore &lt;nr|datei&gt; [confirm]|auto on|off]. */
  void backup(CommandSource src, String[] a) {
    String usage = "/mc backup <server> [list|restore <nr>|auto on|off]";
    String name = CommandSupport.arg(a, 1, usage).toLowerCase(Locale.ROOT);
    if (mgr.get(name) == null) {
      throw new UserException("Server gibt es nicht. (Einstellungen: /mc backups)");
    }
    BackupService b = backupsOrFail();
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "now";
    switch (op) {
      case "now", "jetzt" -> {
        src.sendRichMessage(Msg.info("Backup von <aqua>" + name + "</aqua> läuft …"));
        b.create(name, "manual", m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((e, err) ->
            src.sendRichMessage(err == null ? Msg.ok("Backup fertig: " + Msg.esc(backupLabel(e))
                + " <click:run_command:'/mc backup " + name + " list'><gray>[alle anzeigen]</gray></click>")
                : Msg.error(Msg.describe(err))));
      }
      case "list", "liste" -> CompletableFuture.supplyAsync(() -> {
        try {
          return b.list(name);
        } catch (java.io.IOException e) {
          throw new UserException("Backups nicht lesbar: " + e.getMessage());
        }
      }).whenComplete((list, err) -> {
        if (err != null) {
          src.sendRichMessage(Msg.error(Msg.describe(err)));
          return;
        }
        if (list.isEmpty()) {
          src.sendRichMessage(Msg.info("Noch keine Backups von " + name + ". "
              + "<click:run_command:'/mc backup " + name + "'><green>[Jetzt sichern]</green></click>"));
          return;
        }
        List<String> l = new ArrayList<>();
        l.add("<gold>Backups von " + name + "</gold> <gray>(die letzten " + BackupService.KEEP + " bleiben)</gray>");
        for (int i = 0; i < list.size(); i++) {
          BackupService.Entry e = list.get(i);
          l.add(" <white>" + (i + 1) + ".</white> " + Msg.esc(backupLabel(e)) + " <click:suggest_command:'/mc backup "
              + name + " restore " + (i + 1) + " confirm'><yellow>[einspielen]</yellow></click>");
        }
        CommandSupport.send(src, l);
      });
      case "restore", "einspielen" -> {
        if (a.length < 4) {
          throw new UserException("Benutzung: /mc backup " + name + " restore <nr> confirm – Nummern: /mc backup "
              + name + " list");
        }
        String which = a[3];
        boolean confirm = a.length > 4 && a[4].equalsIgnoreCase("confirm");
        CompletableFuture.supplyAsync(() -> {
          try {
            List<BackupService.Entry> list = b.list(name);
            if (which.matches("\\d+")) {
              int i = Integer.parseInt(which) - 1;
              if (i < 0 || i >= list.size()) {
                throw new UserException("Backup Nr. " + which + " gibt es nicht – /mc backup " + name + " list");
              }
              return list.get(i);
            }
            return list.stream().filter(e -> e.file().equals(which)).findFirst()
                .orElseThrow(() -> new UserException("Backup " + which + " gibt es nicht."));
          } catch (java.io.IOException e) {
            throw new UserException("Backups nicht lesbar: " + e.getMessage());
          }
        }).thenCompose(e -> {
          if (!confirm) {
            src.sendRichMessage(Msg.info("<yellow>" + name + "</yellow> auf den Stand <white>" + Msg.esc(backupLabel(e))
                + "</white> zurücksetzen? Der aktuelle Stand wird vorher gesichert"
                + (mgr.get(name).running ? ", der Server wird dafür gestoppt" : "") + ". "
                + "<click:run_command:'/mc backup " + name + " restore " + e.file() + " confirm'><red>[Ja, einspielen]</red></click>"));
            return CompletableFuture.completedFuture((BackupService.Entry) null);
          }
          src.sendRichMessage(Msg.info("Spiele Backup in <aqua>" + name + "</aqua> ein …"));
          return b.restore(name, e.file(), m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
        }).whenComplete((e, err) -> {
          if (err != null) {
            src.sendRichMessage(Msg.error(Msg.describe(err)));
          } else if (e != null) {
            src.sendRichMessage(Msg.ok(name + " steht wieder auf " + Msg.esc(backupLabel(e)) + ". "
                + "<click:run_command:'/mc start " + name + "'><green>[Starten]</green></click>"));
            mgr.event("⏪ **" + name + "** wurde auf das Backup vom " + backupLabel(e).split(" · ")[0] + " zurückgesetzt");
          }
        });
      }
      case "auto" -> {
        if (a.length < 4 || !(a[3].equalsIgnoreCase("on") || a[3].equalsIgnoreCase("off"))) {
          throw new UserException("Benutzung: /mc backup " + name + " auto on|off");
        }
        boolean on = a[3].equalsIgnoreCase("on");
        state.setBackupExcluded(name, !on);
        src.sendRichMessage(Msg.ok(name + (on ? " wird beim Zeitplan mitgesichert." : " wird beim Zeitplan übersprungen.")));
      }
      default -> throw new UserException("Benutzung: " + usage);
    }
  }

  /** /mc backups [schedule &lt;off|HH:MM|6h&gt;|node &lt;knoten|default&gt;|now]. */
  void backups(CommandSource src, String[] a) {
    BackupService b = backupsOrFail();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "schedule", "zeitplan" -> {
        if (a.length < 3) {
          throw new UserException("Benutzung: /mc backups schedule off|04:30|6h");
        }
        b.setSchedule(a[2]);
        src.sendRichMessage(Msg.ok("Backup-Zeitplan: " + BackupService.describeSchedule(state.backupSchedule())
            + (state.backupSchedule() == null ? "" : " – gesichert werden Server, die seitdem liefen.")));
      }
      case "node", "knoten", "ort" -> {
        if (a.length < 3) {
          throw new UserException("Benutzung: /mc backups node <knoten>|default");
        }
        b.setNode(a[2]);
        src.sendRichMessage(Msg.ok(state.backupNode() == null
            ? "Backups liegen jeweils auf dem Knoten des Servers."
            : "Neue Backups landen auf " + state.backupNode() + "."));
      }
      case "now", "jetzt" -> src.sendRichMessage(b.runNow()
          ? Msg.ok("Sichere alle Server nacheinander – Ergebnis kommt im Feed/Discord.")
          : Msg.error("Es läuft schon ein Backup-Durchlauf."));
      default -> {
        String last = state.backupLastRun() == 0 ? "noch nie" : java.time.Instant.ofEpochMilli(state.backupLastRun())
            .atZone(java.time.ZoneId.of(mgr.settings().timezone())).format(BACKUP_TIME);
        CommandSupport.send(src, List.of(
            "<gold>Backups</gold>",
            " <gray>Zeitplan:</gray> <white>" + BackupService.describeSchedule(state.backupSchedule()) + "</white>"
                + (state.restartTime() != null ? " <gray>(täglicher Neustart " + state.restartTime() + ")</gray>" : ""),
            " <gray>Ort:</gray> <white>" + (state.backupNode() == null ? "Knoten des jeweiligen Servers" : state.backupNode())
                + "</white>",
            " <gray>Aufbewahrung:</gray> <white>die letzten " + BackupService.KEEP + " je Server</white>",
            " <gray>Letzter Lauf:</gray> <white>" + last + (b.lastRunSummary == null ? "" : " – " + Msg.esc(b.lastRunSummary))
                + "</white>",
            " <gray>Ausgenommen:</gray> <white>" + (state.backupExcludedAll().isEmpty() ? "–"
                : String.join(", ", state.backupExcludedAll())) + "</white>",
            " <click:suggest_command:'/mc backups schedule 04:30'><aqua>[Zeitplan]</aqua></click> "
                + "<click:suggest_command:'/mc backups node '><aqua>[Ort]</aqua></click> "
                + "<click:run_command:'/mc backups now'><green>[Alle jetzt sichern]</green></click>"));
      }
    }
  }
}
