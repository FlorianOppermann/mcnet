package de.oppermann.mcnet;

import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** 0.18: Backups – manuell, Zeitplan, Aufbewahrung, Backup-Knoten, Wiederherstellen. */
public class SelfTest16 {
  static int fails = 0;

  static void check(boolean c, String m) {
    System.out.println((c ? "ok   " : "FAIL ") + m);
    if (!c) {
      fails++;
    }
  }

  static long count(Path dir) throws Exception {
    if (!Files.isDirectory(dir)) {
      return 0;
    }
    try (Stream<Path> s = Files.list(dir)) {
      return s.filter(p -> p.getFileName().toString().endsWith(".tar.gz")).count();
    }
  }

  public static void main(String[] a) throws Exception {
    // ------------------------------------------------------------ Zeitplan
    check("04:30".equals(BackupService.parseSchedule("04:30")) && "04:30".equals(BackupService.parseSchedule("4:30")),
        "Uhrzeit");
    check("6h".equals(BackupService.parseSchedule("6h")) && "12h".equals(BackupService.parseSchedule("12")), "Abstand in Stunden");
    check(BackupService.parseSchedule("off") == null && BackupService.parseSchedule("aus") == null, "aus");
    check(SelfTest10.err(() -> BackupService.parseSchedule("25h")) != null && SelfTest10.err(() -> BackupService.parseSchedule("24:00")) != null
        && SelfTest10.err(() -> BackupService.parseSchedule("morgens")) != null, "Unsinn abgelehnt");
    check(BackupService.describeSchedule("6h").equals("alle 6 Stunden") && BackupService.describeSchedule("04:30").equals("täglich um 04:30")
        && BackupService.describeSchedule(null).equals("aus"), "Beschreibung");
    ZoneId z = ZoneId.of("Europe/Berlin");
    ZonedDateTime at0431 = ZonedDateTime.of(2026, 12, 14, 4, 31, 0, 0, z);
    long today0430 = ZonedDateTime.of(2026, 12, 14, 4, 30, 0, 0, z).toInstant().toEpochMilli();
    check(BackupService.due("04:30", 0, at0431), "täglich: kurz nach der Uhrzeit fällig");
    check(!BackupService.due("04:30", today0430 + 1000, at0431), "… aber nur einmal am Tag");
    check(!BackupService.due("04:30", today0430 - 86_400_000L + 1000, at0431.withHour(4).withMinute(29)), "vor der Uhrzeit nicht");
    check(!BackupService.due("04:30", 0, at0431.withHour(9)), "Stunden später nicht nachgeholt (Proxy war aus)");
    long now = at0431.toInstant().toEpochMilli();
    check(BackupService.due("6h", now - 6 * 3600_000L, at0431) && !BackupService.due("6h", now - 3600_000L, at0431), "alle 6 h");

    // ------------------------------------------------------------ Aufbau
    Path localServers = Files.createTempDirectory("local");
    FakeDocker docker = new FakeDocker(localServers);
    Path homeServers = Files.createTempDirectory("home");
    FakeDocker homeDocker = new FakeDocker(homeServers);
    Path data = Files.createTempDirectory("data");
    ProxyServer px = SelfTest10.proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", localServers.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "6", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, new SelfTest3.NullLogger(), cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    mgr.setNetworkState(st);
    List<String> events = new CopyOnWriteArrayList<>();
    mgr.setEvents((t, l) -> events.add(t));
    Files.writeString(data.resolve("nodes.properties"), String.join("\n",
        "homelab.docker=" + homeDocker.url(), "homelab.address=100.64.1.2", "homelab.dir=/opt/mcnet-node/servers",
        "homelab.maxram=6G", "homelab.ports=25600-25609"));
    mgr.loadNodes(data.resolve("nodes.properties"));
    mgr.sync();
    BackupService bk = new BackupService(mgr, st, new SelfTest3.NullLogger(), "Europe/Berlin");
    mgr.setBackups(bk);
    List<String> rcon = new CopyOnWriteArrayList<>();
    mgr.access().rconHook = (s, cmds) -> {
      rcon.addAll(cmds);
      return cmds.stream().map(c -> "").toList();
    };

    mgr.create(new ServerManager.CreateRequest("welt", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    Path worldFile = localServers.resolve("welt/world/level.dat");
    Files.createDirectories(worldFile.getParent());
    Files.writeString(worldFile, "stand-1");
    Files.createDirectories(localServers.resolve("welt/logs"));
    Files.writeString(localServers.resolve("welt/logs/latest.log"), "log");
    check(mgr.get("welt").running, "Server läuft");

    // ------------------------------------------------------------ manuell, im Betrieb
    BackupService.Entry e1 = bk.create("welt", "manual", m -> { }).get(60, TimeUnit.SECONDS);
    Path bdir = localServers.resolve(".backups/welt");
    check(Files.exists(bdir.resolve(e1.file())) && e1.size() > 0 && e1.kind().equals("manual") && e1.node().equals("local"),
        "Backup auf dem Knoten des Servers: " + e1);
    check(rcon.equals(List.of("save-off", "save-all flush", "save-on")), "im Betrieb: save-off/save-all/save-on " + rcon);
    String listing = new String(new ProcessBuilder("tar", "-tzf", bdir.resolve(e1.file()).toString()).start()
        .getInputStream().readAllBytes());
    check(listing.contains("welt/world/level.dat") && listing.contains("welt/server.properties") || listing.contains("welt/world/level.dat"),
        "Archiv enthält den Server-Ordner");
    check(!listing.contains("welt/logs/latest.log"), "Logs nicht im Backup");
    check(!mgr.isBusy("welt"), "Server danach nicht mehr blockiert");

    // ------------------------------------------------------------ Aufbewahrung: die letzten 3
    for (int i = 2; i <= 5; i++) {
      Thread.sleep(1100); // Dateinamen sind sekundengenau
      Files.writeString(worldFile, "stand-" + i);
      bk.create("welt", "manual", m -> { }).get(60, TimeUnit.SECONDS);
    }
    List<BackupService.Entry> list = bk.list("welt");
    check(list.size() == 3 && count(bdir) == 3, "nur die letzten 3 bleiben: " + list.size());
    check(list.get(0).file().compareTo(list.get(2).file()) > 0, "neueste zuerst");

    // ------------------------------------------------------------ Wiederherstellen
    Files.writeString(worldFile, "kaputt");
    BackupService.Entry oldest = list.get(2); // Stand 3
    rcon.clear();
    bk.restore("welt", oldest.file(), m -> { }).get(60, TimeUnit.SECONDS);
    check(Files.readString(worldFile).equals("stand-3"), "Stand 3 wieder da: " + Files.readString(worldFile));
    check(!mgr.get("welt").running, "laufender Server wurde dafür gestoppt");
    List<BackupService.Entry> after = bk.list("welt");
    check(after.stream().filter(x -> x.kind().equals("restore")).count() == 1, "Sicherheitskopie des alten Stands angelegt");
    check(after.stream().anyMatch(x -> x.file().equals(oldest.file())), "eingespieltes Backup bleibt erhalten");
    check(!Files.exists(localServers.resolve("welt.restoring")), "kein Zwischenordner übrig");
    check(SelfTest10.err(() -> bk.restore("welt", "irgendwas.zip", m -> { })) != null, "unbekanntes Backup abgelehnt");
    String miss = SelfTest10.err(() -> bk.restore("welt", "20200101-000000-manual.tar.gz", m -> { }).get(30, TimeUnit.SECONDS));
    check(miss != null && miss.contains("gibt es nicht"), "fehlendes Backup: " + miss);

    // ------------------------------------------------------------ Backup-Knoten
    check(SelfTest10.err(() -> { bk.setNode("mond"); return null; }) != null, "unbekannter Knoten abgelehnt");
    bk.setNode("homelab");
    check("homelab".equals(st.backupNode()), "Backup-Knoten gesetzt");
    Files.writeString(worldFile, "stand-remote");
    Thread.sleep(1100);
    BackupService.Entry r1 = bk.create("welt", "manual", m -> { }).get(60, TimeUnit.SECONDS);
    Path hdir = homeServers.resolve(".backups/welt");
    check(r1.node().equals("homelab") && Files.exists(hdir.resolve(r1.file())) && !Files.exists(bdir.resolve(r1.file())),
        "Backup landet auf dem Backup-Knoten: " + r1);
    check(bk.list("welt").stream().anyMatch(x -> x.node().equals("homelab")) && bk.list("welt").stream().anyMatch(x -> x.node().equals("local")),
        "Liste zeigt beide Orte");
    Files.writeString(worldFile, "kaputt-2");
    bk.restore("welt", r1.file(), m -> { }).get(60, TimeUnit.SECONDS);
    check(Files.readString(worldFile).equals("stand-remote"), "vom Backup-Knoten eingespielt");
    check(!Files.exists(bdir.resolve(r1.file())), "Zwischenkopie danach entfernt");
    bk.setNode("default");
    check(st.backupNode() == null, "zurück auf Standard");

    // ------------------------------------------------------------ Zeitplan-Lauf
    mgr.create(new ServerManager.CreateRequest("zwei", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    mgr.create(new ServerManager.CreateRequest("drei", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    st.setBackupExcluded("drei", true);
    bk.setSchedule("6h");
    check("6h".equals(st.backupSchedule()) && st.backupDirty().contains("welt") && !st.backupDirty().contains("drei"),
        "Zeitplan an: alle (außer ausgenommene) einmal vormerken " + st.backupDirty());
    events.clear();
    bk.tick();
    for (int i = 0; i < 300 && (bk.scheduledRunning() || events.isEmpty()); i++) {
      Thread.sleep(100);
    }
    check(!bk.scheduledRunning() && events.stream().anyMatch(t -> t.contains("Automatisches Backup") && t.contains("zwei")
        && t.contains("welt") && !t.contains("drei")), "Lauf sichert vorgemerkte Server: " + events);
    check(count(localServers.resolve(".backups/zwei")) == 1 && count(localServers.resolve(".backups/drei")) == 0,
        "zwei gesichert, drei ausgenommen");
    check(st.backupLastRun() > 0 && !BackupService.due("6h", st.backupLastRun(), ZonedDateTime.now(z)), "erst in 6 h wieder fällig");
    check(st.backupDirty().contains("zwei"), "laufender Server bleibt vorgemerkt (ändert sich weiter)");

    // ------------------------------------------------------------ Persistenz, Löschen, Audit
    NetworkState re = NetworkState.load(data.resolve("state.json"), new SelfTest3.NullLogger());
    check("6h".equals(re.backupSchedule()) && re.backupExcluded("drei") && re.backupLastRun() > 0, "Einstellungen gespeichert");
    st.forgetServer("drei");
    check(!st.backupExcluded("drei"), "gelöschter Server vergessen");
    check(java.util.Arrays.equals(McCommand.auditEntry("backup", new String[] {"backup", "welt"}), new String[] {"backup", "welt", null}),
        "Audit: backup");
    String[] ar = McCommand.auditEntry("backup", new String[] {"backup", "welt", "restore", "2", "confirm"});
    check(ar != null && ar[0].equals("backup restore") && ar[2].equals("2"), "Audit: restore");
    check(McCommand.auditEntry("backup", new String[] {"backup", "welt", "restore", "2"}) == null, "Audit: Rückfrage zählt nicht");
    String[] as = McCommand.auditEntry("backups", new String[] {"backups", "schedule", "04:30"});
    check(as != null && as[0].equals("backups schedule") && "04:30".equals(as[2]), "Audit: Zeitplan");

    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES");
    System.exit(fails);
  }
}
