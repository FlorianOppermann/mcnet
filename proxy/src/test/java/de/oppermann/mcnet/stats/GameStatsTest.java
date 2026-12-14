package de.oppermann.mcnet.stats;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.testsupport.FakeDocker;
import de.oppermann.mcnet.testsupport.FakeVelocity;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.web.WebResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** 0.21: Spielerstatistik aus den Welten (Ranglisten pro Server/Netzwerk, gesamt/Woche). */
public class GameStatsTest {

  static final UUID FLO = UUID.fromString("11111111-2222-3333-4444-555555555555");
  static final UUID MIA = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
  static final UUID TOM = UUID.fromString("99999999-8888-7777-6666-555555555555");

  public static String statsJson(int mobKills, int deaths, int stone, int diamondOre, int placedStone, int sword, long walkCm,
      long elytraCm, long fallCm) {
    return "{\"stats\":{\"minecraft:custom\":{\"minecraft:mob_kills\":" + mobKills + ",\"minecraft:deaths\":" + deaths
        + ",\"minecraft:player_kills\":1,\"minecraft:walk_one_cm\":" + walkCm + ",\"minecraft:sprint_one_cm\":1000"
        + ",\"minecraft:aviate_one_cm\":" + elytraCm + ",\"minecraft:fall_one_cm\":" + fallCm
        + ",\"minecraft:boat_one_cm\":500,\"minecraft:horse_one_cm\":300,\"minecraft:swim_one_cm\":200,\"minecraft:play_time\":72000},"
        + "\"minecraft:mined\":{\"minecraft:stone\":" + stone + ",\"minecraft:deepslate_diamond_ore\":" + diamondOre
        + ",\"create:zinc_ore\":2,\"create:andesite_casing\":1},"
        + "\"minecraft:used\":{\"minecraft:stone\":" + placedStone + ",\"minecraft:diamond_sword\":" + sword
        + ",\"create:andesite_casing\":4,\"create:wrench\":9}},\"DataVersion\":4189}";
  }

  public static String adv(int done) {
    StringBuilder b = new StringBuilder("{");
    for (int i = 0; i < done; i++) {
      b.append("\"minecraft:story/a").append(i).append("\":{\"criteria\":{},\"done\":true},");
    }
    b.append("\"minecraft:story/open\":{\"criteria\":{},\"done\":false},");
    b.append("\"minecraft:recipes/misc/x\":{\"criteria\":{},\"done\":true},\"DataVersion\":4189}");
    return b.toString();
  }

  static void write(Path p, String s) throws Exception {
    Files.createDirectories(p.getParent());
    Files.writeString(p, s);
  }

  static long rowValue(List<GameStats.Row> rows, String name) {
    return rows.stream().filter(r -> r.name().equals(name)).mapToLong(GameStats.Row::value).findFirst().orElse(-1);
  }

  static void waitScan(GameStats gs, long after) throws Exception {
    for (int i = 0; i < 200 && gs.lastScan() <= after; i++) {
      Thread.sleep(25);
    }
  }

  @Test
  void ranksPlayersPerServerAndWeek() throws Exception {
    // ------------------------------------------------------------ Dateien auswerten
    Map<String, Long> v = StatsFiles.parseStats(statsJson(12, 3, 100, 5, 40, 7, 5000, 250_000, 900));
    assertTrue(v.get("mob_kills") == 12 && v.get("deaths") == 3 && v.get("player_kills") == 1, "Kämpfe & Tode");
    assertTrue(v.get("mined") == 108 && v.get("ores") == 7, "abgebaut 108, davon Erze 7 (auch Mod-Erz)");
    assertTrue(v.get("placed") == 44, "platziert: Stein + Mod-Block, nicht Schwert/Schraubenschlüssel: " + v.get("placed"));
    assertTrue(v.get("walk") == 6000 && v.get("elytra") == 250_000 && v.get("boat") == 500 && v.get("ride") == 300
        && v.get("swim") == 200, "Strecken je Art");
    assertTrue(v.get("distance") == 6000 + 250_000 + 500 + 300 + 200, "Strecke gesamt ohne Fallen: " + v.get("distance"));
    assertTrue(StatsFiles.parseStats("{\"stat.mobKills\":3}").isEmpty(), "altes Format (vor 1.13) wird übersprungen");
    assertTrue(StatsFiles.countAdvancements(adv(4)) == 4, "Fortschritte ohne Rezepte und Unfertige");
    assertTrue(Metrics.distance(250_000).equals("2,5 km") && Metrics.distance(4_550).equals("45 m")
        && Metrics.distance(123_456_789).equals("1.235 km"), "Strecken lesbar");
    assertTrue(Metrics.format(Metrics.metric("mined"), 12345).equals("12.345"), "Tausenderpunkte");
    assertTrue(Metrics.alias("kills").equals("mob_kills") && Metrics.alias("Fortschritte").equals("advancements"),
        "deutsche Kurzwörter");
    assertTrue(TestSupport.errorOf(() -> Metrics.metric("quatsch")).contains("kills"), "unbekannter Wert nennt Möglichkeiten");
    ZonedDateTime mon = ZonedDateTime.of(2026, 12, 14, 0, 30, 0, 0, ZoneId.of("Europe/Berlin"));
    assertTrue(GameStats.weekId(mon).equals("2026-W51") && GameStats.weekId(mon.minusHours(1)).equals("2026-W50"),
        "Woche wechselt Montag 0 Uhr");

    // ------------------------------------------------------------ Netzwerk aufsetzen
    Path local = Files.createTempDirectory("gs-servers");
    FakeDocker docker = new FakeDocker(local);
    Path data = Files.createTempDirectory("gs-data");
    ProxyServer px = FakeVelocity.proxy();
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET", "geheim", "MCNET_HOST_SERVERS_DIR", "/opt/x",
        "MCNET_SERVERS_DIR", local.toString(), "MCNET_DOCKER_URL", docker.url(), "MCNET_ADMINS", "Florian",
        "MCNET_AUTO_OP", "false", "MCNET_MAX_RUNNING", "6", "MCNET_MAX_RAM", "8G"));
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    NetworkState st = NetworkState.load(data.resolve("state.json"), TestSupport.LOG);
    mgr.setNetworkState(st);
    mgr.sync();
    mgr.creator().create(new ServerManager.CreateRequest("survival", ServerType.PAPER, "1.21.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    mgr.creator().create(new ServerManager.CreateRequest("neu", ServerType.PAPER, "26.4", "2G", "Florian", Map.of()), m -> { })
        .get(60, TimeUnit.SECONDS);
    write(local.resolve("survival/world/stats/" + FLO + ".json"), statsJson(10, 2, 100, 4, 50, 1, 100_000, 0, 0));
    write(local.resolve("survival/world/stats/" + MIA + ".json"), statsJson(30, 5, 10, 0, 5, 0, 20_000, 500_000, 0));
    write(local.resolve("survival/world/advancements/" + FLO + ".json"), adv(12));
    write(local.resolve("survival/world/advancements/" + MIA + ".json"), adv(3));
    // Mia kennt der Proxy noch nicht – ihr Name kommt aus usercache.json
    write(local.resolve("survival/usercache.json"), "[{\"name\":\"Mia\",\"uuid\":\"" + MIA + "\",\"expiresOn\":\"x\"}]");
    // 26.x: players/stats
    write(local.resolve("neu/world/players/stats/" + FLO + ".json"), statsJson(5, 1, 20, 1, 10, 0, 10_000, 0, 0));
    write(local.resolve("neu/world/players/advancements/" + FLO + ".json"), adv(2));

    PlaytimeStats play = new PlaytimeStats(data.resolve("stats.json"), TestSupport.LOG, "Europe/Berlin");
    AtomicLong now = new AtomicLong(mon.plusDays(2).toInstant().toEpochMilli()); // Mittwoch der Woche 51
    play.connected(FLO, "Florian", "survival", now.get() - 7200_000L);
    play.connected(FLO, "Florian", "neu", now.get() - 3600_000L);
    play.disconnected(FLO, now.get());
    GameStats gs = new GameStats(mgr, play, data.resolve("gamestats.json"), TestSupport.LOG, "Europe/Berlin");
    gs.clock = now::get;
    mgr.setGameStats(gs);
    gs.seen(FLO, "Florian");

    // ------------------------------------------------------------ erster Lauf: alle Server lesen
    gs.tick();
    waitScan(gs, 0);
    assertTrue(gs.lastScan() == now.get(), "erster Lauf liest alle Server (auch gestoppte)");
    List<GameStats.Row> kills = gs.top("mob_kills", null, false, 10);
    assertTrue(rowValue(kills, "Mia") == 30 && rowValue(kills, "Florian") == 15, "Netzwerk: Florian 10 + 5 = 15, Mia 30");
    assertTrue(kills.get(0).name().equals("Mia"), "Mia vorn");
    assertTrue(rowValue(gs.top("mob_kills", "survival", false, 10), "Florian") == 10
        && rowValue(gs.top("mob_kills", "neu", false, 10), "Florian") == 5, "pro Server");
    assertTrue(rowValue(gs.top("advancements", null, false, 10), "Florian") == 14, "Fortschritte aus beiden Layouts (12 + 2)");
    assertTrue(rowValue(gs.top("playtime", null, false, 10), "Florian") == 2 * 3600, "Spielzeit vom Proxy: 2 h");
    assertTrue(rowValue(gs.top("playtime", "neu", false, 10), "Florian") == 3600, "Spielzeit pro Server");
    assertTrue(gs.top("mob_kills", null, true, 10).isEmpty(), "Woche, in der mcnet anfängt zu zählen: alles Vorherige zählt nicht");

    // ------------------------------------------------------------ später in derselben Woche
    mgr.get("survival").running = true;
    gs.tick(); // vormerken; 10-Minuten-Abstand noch nicht um
    write(local.resolve("survival/world/stats/" + FLO + ".json"), statsJson(18, 3, 160, 4, 50, 1, 100_000, 0, 0));
    write(local.resolve("survival/world/stats/" + TOM + ".json"), statsJson(2, 0, 3, 0, 0, 0, 500, 0, 0));
    gs.seen(TOM, "Tom");
    long before = gs.lastScan();
    now.addAndGet(GameStats.SCAN_INTERVAL_MS + 1000);
    gs.tick();
    waitScan(gs, before);
    assertTrue(rowValue(gs.top("mob_kills", null, true, 10), "Florian") == 8, "diese Woche: +8 Kills");
    assertTrue(rowValue(gs.top("mob_kills", null, false, 10), "Florian") == 23, "gesamt: 23");
    assertTrue(rowValue(gs.top("mined", null, true, 10), "Florian") == 60, "diese Woche: +60 Blöcke");
    assertTrue(rowValue(gs.top("mob_kills", null, true, 10), "Tom") == 0 || rowValue(gs.top("mob_kills", null, true, 10), "Tom") == -1,
        "neu in der Start-Woche zählt erst ab jetzt");

    // ------------------------------------------------------------ neue Woche
    now.set(mon.plusDays(7).plusHours(2).toInstant().toEpochMilli()); // Montag Woche 52
    before = gs.lastScan();
    write(local.resolve("survival/world/stats/" + FLO + ".json"), statsJson(25, 3, 160, 4, 50, 1, 100_000, 0, 0));
    write(local.resolve("survival/world/stats/" + "bbbbbbbb-0000-0000-0000-000000000001" + ".json"),
        statsJson(4, 0, 9, 0, 0, 0, 0, 0, 0));
    gs.seen(UUID.fromString("bbbbbbbb-0000-0000-0000-000000000001"), "Neuling");
    gs.tick();
    waitScan(gs, before);
    play.connected(FLO, "Florian", "survival", now.get());
    play.disconnected(FLO, now.get() + 1800_000L);
    List<GameStats.Row> wk = gs.top("mob_kills", null, true, 10);
    assertTrue(rowValue(wk, "Florian") == 7, "neue Woche zählt ab Wochenstand (survival 18 → 25): " + rowValue(wk, "Florian"));
    assertTrue(rowValue(wk, "Neuling") == 4, "neu in dieser Woche: alles zählt");
    assertTrue(rowValue(gs.top("playtime", null, true, 10), "Florian") == 1800, "Spielzeit diese Woche: 30 min");
    assertTrue(rowValue(gs.top("playtime", null, false, 10), "Florian") == 2 * 3600 + 1800, "Spielzeit gesamt läuft weiter");

    // Welt zurückgesetzt
    before = gs.lastScan();
    write(local.resolve("survival/world/stats/" + FLO + ".json"), statsJson(1, 0, 2, 0, 0, 0, 0, 0, 0));
    now.addAndGet(GameStats.SCAN_INTERVAL_MS + 1000);
    gs.tick();
    waitScan(gs, before);
    assertTrue(rowValue(gs.top("mob_kills", "survival", true, 10), "Florian") == 1, "Welt zurückgesetzt → Woche zählt neu");

    // ------------------------------------------------------------ Profil
    Map<String, Object> prof = gs.profile("florian");
    assertTrue(prof != null && prof.get("name").equals("Florian"), "Profil mit Schreibweise");
    Map<String, Object> mk = Json.arr(prof.get("metrics")).stream().map(Json::obj)
        .filter(m -> m.get("id").equals("mob_kills")).findFirst().orElseThrow();
    assertTrue(mk.get("total").equals(6L) && mk.get("rank").equals(2), "Profil: Kills 1 + 5, Platz 2 hinter Mia: " + mk);
    List<Object> srv = Json.arr(prof.get("servers"));
    assertTrue(srv.size() == 2 && srv.stream().map(Json::obj).anyMatch(s -> s.get("server").equals("neu")), "Profil pro Server");
    assertTrue(gs.profile("niemand") == null, "unbekannter Spieler");

    // ------------------------------------------------------------ Web
    WebResponse r = gs.web().api("top", Map.of("metric", "kills", "server", "*", "period", "total"));
    Map<String, Object> top = Json.obj(Json.parse(new String(r.body, StandardCharsets.UTF_8)));
    assertTrue(r.status == 200 && Json.arr(top.get("rows")).size() == 4, "API top (Kurzwort): " + top.get("rows"));
    assertTrue(gs.web().api("top", Map.of("metric", "quatsch")).status == 400, "API: falscher Wert → 400");
    assertTrue(gs.web().api("player", Map.of("name", "Mia")).status == 200 && gs.web().api("player", Map.of("name", "x")).status == 404, "API player");
    Map<String, Object> meta = Json.obj(Json.parse(new String(gs.web().api("meta", Map.of()).body, StandardCharsets.UTF_8)));
    assertTrue(Json.arr(meta.get("servers")).containsAll(List.of("survival", "neu")) && Json.arr(meta.get("metrics")).size() == 14
        && Json.arr(meta.get("players")).contains("Mia"), "API meta");
    assertTrue(Json.arr(Json.obj(Json.parse(new String(gs.web().api("highlights", Map.of()).body, StandardCharsets.UTF_8))).get("rows"))
        .stream().map(Json::obj).anyMatch(x -> x.get("id").equals("elytra") && x.get("name").equals("Mia")), "Spitzenreiter");
    WebResponse page = gs.web().servePublic("/stats/", Map.of());
    assertTrue(page.status == 200 && new String(page.body, StandardCharsets.UTF_8).contains("stats.js"), "öffentliche Seite");
    assertTrue(gs.web().servePublic("/stats/stats.js", Map.of()).status == 200 && gs.web().servePublic("/stats/../x", Map.of()).status == 404,
        "Dateien der Seite, sonst nichts");
    assertTrue(gs.web().servePublic("/stats", Map.of()).status == 302, "/stats → /stats/");
    gs.setPublicPage(false);
    assertTrue(gs.web().servePublic("/stats/", Map.of()).status == 404 && gs.web().servePublic("/stats/api/meta", Map.of()).status == 404,
        "ausgeschaltet → 404");
    gs.setPublicPage(true);

    // ------------------------------------------------------------ Lobby-Bestenliste
    Map<String, Object> b0 = gs.board(0);
    Map<String, Object> b1 = gs.board(1);
    Map<String, Object> b7 = gs.board(Metrics.BOARD.size());
    assertTrue(b0.get("title").equals("Spielzeit im Netzwerk") && b1.get("title").equals("Mob-Kills im Netzwerk")
        && b7.get("title").equals("Spielzeit – diese Woche"), "Bestenliste wechselt: " + b0.get("title") + " / " + b7.get("title"));
    assertTrue(Json.obj(Json.arr(b1.get("top")).get(0)).get("text").equals("30"), "Bestenliste: Text");

    // ------------------------------------------------------------ Befehle
    McCommand mc = new McCommand(px, mgr, st, cfg);
    mc.setStats(play);
    Player flo = FakeVelocity.player("Florian", FLO);
    Player mia = FakeVelocity.player("Mia", MIA);
    mc.dispatch(mia, new String[] {"stats", "top", "kills", "woche"});
    String out = String.join("\n", FakeVelocity.msgs.get("Mia"));
    assertTrue(out.contains("Mob-Kills") && out.contains("diese Woche") && out.contains("Neuling"), "/stats top kills woche");
    FakeVelocity.msgs.get("Mia").clear();
    mc.dispatch(mia, new String[] {"stats", "top", "erze", "survival"});
    out = String.join("\n", FakeVelocity.msgs.get("Mia"));
    assertTrue(out.contains("Erze abgebaut") && out.contains("survival"), "/stats top erze survival");
    FakeVelocity.msgs.get("Mia").clear();
    mc.dispatch(mia, new String[] {"stats", "Florian"});
    out = String.join("\n", FakeVelocity.msgs.get("Mia"));
    assertTrue(out.contains("Florian") && out.contains("Abgebaute Blöcke") && out.contains("#"), "/stats Florian: " + out.replace('\n', '|'));
    FakeVelocity.msgs.get("Mia").clear();
    mc.dispatch(mia, new String[] {"stats", "public", "off"});
    assertTrue(gs.publicPage() && String.join("", FakeVelocity.msgs.get("Mia")).contains("Admins"), "public nur für Admins");
    mc.dispatch(flo, new String[] {"stats", "public", "off"});
    assertTrue(!gs.publicPage(), "Admin schaltet die Seite aus");
    mc.dispatch(flo, new String[] {"stats", "public", "on"});
    assertTrue(mc.statsCommands().suggestStats(flo, new String[] {"stats", "top", "k"}).contains("kills")
        && mc.statsCommands().suggestStats(flo, new String[] {"stats", "top", "kills", "s"}).contains("survival"), "Tab-Vervollständigung");

    // ------------------------------------------------------------ Speichern, Löschen
    gs.save();
    GameStats again = new GameStats(mgr, play, data.resolve("gamestats.json"), TestSupport.LOG, "Europe/Berlin");
    again.clock = now::get;
    assertTrue(rowValue(again.top("mob_kills", null, true, 10), "Neuling") == 4
        && rowValue(again.top("mob_kills", null, false, 10), "Mia") == 30, "nach Neustart alles noch da");
    mgr.get("neu").running = false;
    mgr.lifecycle().delete("neu").get(30, TimeUnit.SECONDS);
    assertTrue(rowValue(gs.top("advancements", null, false, 10), "Florian") == 12 && !gs.servers().contains("neu"),
        "Server gelöscht → seine Werte weg");

  }
}
