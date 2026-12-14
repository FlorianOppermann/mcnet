package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** /mc backup und /mc backups: Sicherungen anlegen, auflisten, zurückspielen, Zeitplan und Backup-Knoten. */
final class BackupCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;

  private static final java.time.format.DateTimeFormatter BACKUP_TIME =
      java.time.format.DateTimeFormatter.ofPattern("dd.MM. HH:mm");

  BackupCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  private BackupService backupsOrFail() {
    BackupService b = mgr.backups();
    if (b == null) {
      throw new UserException(I18n.tr("backupcommands.backups_sind_noch_nicht_bereit"));
    }
    return b;
  }

  String backupLabel(BackupService.Entry e) {
    String when = java.time.Instant.ofEpochMilli(e.time()).atZone(java.time.ZoneId.of(mgr.settings().timezone()))
        .format(BACKUP_TIME);
    String kind = switch (e.kind()) {
      case "auto" -> "automatisch";
      case "manual" -> "manuell";
      default -> I18n.tr("backupcommands.vor_wiederherstellung");
    };
    return when + " · " + kind + " · " + BackupService.size(e.size()) + " · " + e.node();
  }

  /** /mc backup &lt;server&gt; [list|restore &lt;nr|datei&gt; [confirm]|auto on|off]. */
  void backup(CommandSource src, String[] a) {
    String usage = I18n.tr("backupcommands.mc_backup_list_restore_auto");
    String name = CommandSupport.arg(a, 1, usage).toLowerCase(Locale.ROOT);
    if (mgr.get(name) == null) {
      throw new UserException(I18n.tr("backupcommands.server_gibt_es_nicht_einstellungen"));
    }
    BackupService b = backupsOrFail();
    String op = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "now";
    switch (op) {
      case "now", "jetzt" -> {
        src.sendRichMessage(Msg.info(I18n.tr("backupcommands.backup_von_laeuft", "name", name)));
        b.create(name, "manual", m -> src.sendRichMessage(Msg.info(Msg.esc(m)))).whenComplete((e, err) ->
            src.sendRichMessage(err == null ? Msg.ok(I18n.tr("backupcommands.backup_fertig_alle_anzeigen", "backupLabel", Msg.esc(backupLabel(e)), "name", name))
                : Msg.error(Msg.describe(err))));
      }
      case "list", "liste" -> CompletableFuture.supplyAsync(() -> {
        try {
          return b.list(name);
        } catch (java.io.IOException e) {
          throw new UserException(I18n.tr("backupcommands.backups_nicht_lesbar", "message", e.getMessage()));
        }
      }).whenComplete((list, err) -> {
        if (err != null) {
          src.sendRichMessage(Msg.error(Msg.describe(err)));
          return;
        }
        if (list.isEmpty()) {
          src.sendRichMessage(Msg.info(I18n.tr("backupcommands.noch_keine_backups_von_jetzt", "name", name, "name2", name)));
          return;
        }
        List<String> l = new ArrayList<>();
        l.add(I18n.tr("backupcommands.backups_von_letzten_bleiben", "name", name, "KEEP", BackupService.KEEP));
        for (int i = 0; i < list.size(); i++) {
          BackupService.Entry e = list.get(i);
          l.add(I18n.tr("backupcommands.einspielen", "value", (i + 1), "backupLabel", Msg.esc(backupLabel(e)), "name", name, "value2", (i + 1)));
        }
        CommandSupport.send(src, l);
      });
      case "restore", "einspielen" -> {
        if (a.length < 4) {
          throw new UserException(I18n.tr("backupcommands.benutzung_mc_backup_restore_confirm", "name", name, "name2", name));
        }
        String which = a[3];
        boolean confirm = a.length > 4 && a[4].equalsIgnoreCase("confirm");
        CompletableFuture.supplyAsync(() -> {
          try {
            List<BackupService.Entry> list = b.list(name);
            if (which.matches("\\d+")) {
              int i = Integer.parseInt(which) - 1;
              if (i < 0 || i >= list.size()) {
                throw new UserException(I18n.tr("backupcommands.backup_nr_gibt_es_nicht", "which", which, "name", name));
              }
              return list.get(i);
            }
            return list.stream().filter(e -> e.file().equals(which)).findFirst()
                .orElseThrow(() -> new UserException(I18n.tr("backupcommands.backup_gibt_es_nicht", "which", which)));
          } catch (java.io.IOException e) {
            throw new UserException(I18n.tr("backupcommands.backups_nicht_lesbar", "message", e.getMessage()));
          }
        }).thenCompose(e -> {
          if (!confirm) {
            src.sendRichMessage(Msg.info(I18n.tr("backupcommands.auf_den_stand_zuruecksetzen_aktuelle", "name", name, "backupLabel", Msg.esc(backupLabel(e)), "value", (mgr.get(name).running ? I18n.tr("backupcommands.server_wird_dafuer_gestoppt") : ""), "name2", name, "file", e.file())));
            return CompletableFuture.completedFuture((BackupService.Entry) null);
          }
          src.sendRichMessage(Msg.info(I18n.tr("backupcommands.spiele_backup_in", "name", name)));
          return b.restore(name, e.file(), m -> src.sendRichMessage(Msg.info(Msg.esc(m))));
        }).whenComplete((e, err) -> {
          if (err != null) {
            src.sendRichMessage(Msg.error(Msg.describe(err)));
          } else if (e != null) {
            src.sendRichMessage(Msg.ok(I18n.tr("backupcommands.steht_wieder_auf_starten", "name", name, "backupLabel", Msg.esc(backupLabel(e)), "name2", name)));
            mgr.event(I18n.shared(() -> I18n.tr("backupcommands.wurde_auf_backup_vom_zurueckgesetzt", "name", name, "value", backupLabel(e).split(" · ")[0])));
          }
        });
      }
      case "auto" -> {
        if (a.length < 4 || !(a[3].equalsIgnoreCase("on") || a[3].equalsIgnoreCase("off"))) {
          throw new UserException(I18n.tr("backupcommands.benutzung_mc_backup_auto_on", "name", name));
        }
        boolean on = a[3].equalsIgnoreCase("on");
        state.setBackupExcluded(name, !on);
        src.sendRichMessage(Msg.ok(name + (on ? I18n.tr("backupcommands.wird_beim_zeitplan_mitgesichert") : I18n.tr("backupcommands.wird_beim_zeitplan_uebersprungen"))));
      }
      default -> throw new UserException(I18n.tr("backupcommands.benutzung", "usage", usage));
    }
  }

  /** /mc backups [schedule &lt;off|HH:MM|6h&gt;|node &lt;knoten|default&gt;|now]. */
  void backups(CommandSource src, String[] a) {
    BackupService b = backupsOrFail();
    String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "status";
    switch (op) {
      case "schedule", "zeitplan" -> {
        if (a.length < 3) {
          throw new UserException(I18n.tr("backupcommands.benutzung_mc_backups_schedule_off"));
        }
        b.setSchedule(a[2]);
        src.sendRichMessage(Msg.ok(I18n.tr("backupcommands.backup_zeitplan", "describeSchedule", BackupService.describeSchedule(state.backupSchedule()), "value", (state.backupSchedule() == null ? "" : I18n.tr("backupcommands.gesichert_werden_server_seitdem_liefen")))));
      }
      case "node", "knoten", "ort" -> {
        if (a.length < 3) {
          throw new UserException(I18n.tr("backupcommands.benutzung_mc_backups_node_default"));
        }
        b.setNode(a[2]);
        src.sendRichMessage(Msg.ok(state.backupNode() == null
            ? I18n.tr("backupcommands.backups_liegen_jeweils_auf_dem")
            : I18n.tr("backupcommands.neue_backups_landen_auf", "backupNode", state.backupNode())));
      }
      case "now", "jetzt" -> src.sendRichMessage(b.runNow()
          ? Msg.ok(I18n.tr("backupcommands.sichere_alle_server_nacheinander_ergebnis"))
          : Msg.error(I18n.tr("backupcommands.es_laeuft_schon_backup_durchlauf")));
      default -> {
        String last = state.backupLastRun() == 0 ? I18n.tr("backupcommands.noch_nie") : java.time.Instant.ofEpochMilli(state.backupLastRun())
            .atZone(java.time.ZoneId.of(mgr.settings().timezone())).format(BACKUP_TIME);
        CommandSupport.send(src, List.of(
            I18n.tr("backupcommands.backups"),
            I18n.tr("backupcommands.zeitplan", "describeSchedule", BackupService.describeSchedule(state.backupSchedule()), "value", (state.restartTime() != null ? I18n.tr("backupcommands.taeglicher_neustart", "restartTime", state.restartTime()) : "")),
            I18n.tr("backupcommands.ort", "value", (state.backupNode() == null ? I18n.tr("backupcommands.knoten_des_jeweiligen_servers") : state.backupNode())),
            I18n.tr("backupcommands.aufbewahrung_letzten_je_server", "KEEP", BackupService.KEEP),
            I18n.tr("backupcommands.letzter_lauf", "last", last, "value", (b.lastRunSummary == null ? "" : " – " + Msg.esc(b.lastRunSummary))),
            I18n.tr("backupcommands.ausgenommen", "value", (state.backupExcludedAll().isEmpty() ? "–"
                : String.join(", ", state.backupExcludedAll()))),
            I18n.tr("backupcommands.zeitplan_ort_alle_jetzt_sichern")));
      }
    }
  }
}
