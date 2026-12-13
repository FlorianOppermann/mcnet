package de.oppermann.mcnet.lobby;

import de.oppermann.mcnet.lobby.bridge.ProxyBridge;
import de.oppermann.mcnet.lobby.parkour.Parkour;
import de.oppermann.mcnet.lobby.ui.Menus;
import de.oppermann.mcnet.lobby.world.LobbyObjects;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import java.io.File;
import java.nio.file.*;
import java.util.logging.Logger;

public class LobbyTest {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  public static void main(String[] a) throws Exception {
    check(LobbyObjects.Target.parse("server:De2").id().equals("server:de2"), "target parse");
    try { LobbyObjects.Target.parse("foo:x"); check(false, "bad target"); } catch (IllegalArgumentException e) { check(true, "bad target"); }
    File f = Files.createTempDirectory("lo").resolve("objects.json").toFile();
    Logger log = Logger.getLogger("t");
    LobbyObjects o = new LobbyObjects(f, log);
    LobbyObjects.Npc n = new LobbyObjects.Npc(); n.id = o.newId("npc"); n.loc = new LobbyObjects.Loc("world", 1.5, 64, -3.5, 90f, 0f); n.skin = "PixHD"; n.target = LobbyObjects.Target.parse("server:de2");
    o.npcs.put(n.id, n);
    LobbyObjects.Portal p = new LobbyObjects.Portal(); p.id = o.newId("portal"); p.world = "world"; p.x1=1; p.y1=64; p.z1=1; p.x2=3; p.y2=66; p.z2=1; p.target = LobbyObjects.Target.parse("warp:parkour");
    o.portals.put(p.id, p);
    o.warps.put("parkour", new LobbyObjects.Loc("world", 10, 70, 10, 0f, 0f));
    o.save();
    LobbyObjects o2 = new LobbyObjects(f, log);
    check(o2.npcs.get("npc1").skin.equals("PixHD") && o2.npcs.get("npc1").loc.yaw() == 90f && o2.portals.get("portal2").y2 == 66 && o2.warps.containsKey("parkour"), "roundtrip " + Files.readString(f.toPath()));
    check(o2.newId("npc").equals("npc3"), "next id continues");
        String bt = WorldObjects.boardText(java.util.List.of(java.util.Map.of("name", "Flo", "text", "2 h"), java.util.Map.of("name", "T<o>m", "text", "5 min")));
    check(bt.contains("1. Flo") && bt.contains("2 h") && bt.contains("2. T\\<o>m") && !bt.contains("noch keine"), "Bestenlisten-Text " + bt);
    check(WorldObjects.boardText(java.util.List.of()).contains("noch keine Daten"), "Leere Bestenliste");
    check(WorldObjects.boardText("Mob-Kills – diese Woche", java.util.List.of(java.util.Map.of("name", "Mia", "text", "30"))).contains("Mob-Kills – diese Woche</gray>"), "Bestenliste mit wechselndem Titel");
parkour();
    setup();
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }

  // ------------------------------------------------------------ Parkour (mit Test-Ersatz für Location/Bukkit)
  static final java.util.Map<String, org.bukkit.Material> blocks = new java.util.HashMap<>();
  static final java.util.List<String> said = new java.util.ArrayList<>();
  static final java.util.List<String> sent = new java.util.ArrayList<>();
  static final java.util.List<org.bukkit.Location> tps = new java.util.ArrayList<>();
  static org.bukkit.World world;

  static org.bukkit.Location loc(double x, double y, double z) { return new org.bukkit.Location(world, x, y, z, 90f, 0f); }

  static org.bukkit.block.Block block(org.bukkit.Location l) {
    String k = l.getBlockX() + ":" + l.getBlockY() + ":" + l.getBlockZ();
    return (org.bukkit.block.Block) java.lang.reflect.Proxy.newProxyInstance(LobbyTest.class.getClassLoader(), new Class<?>[]{org.bukkit.block.Block.class},
        (o, m, a) -> switch (m.getName()) {
          case "getType" -> blocks.getOrDefault(k, org.bukkit.Material.AIR);
          case "setType" -> { blocks.put(k, (org.bukkit.Material) a[0]); yield null; }
          case "isEmpty" -> blocks.getOrDefault(k, org.bukkit.Material.AIR) == org.bukkit.Material.AIR;
          case "isLiquid" -> { org.bukkit.Material t = blocks.getOrDefault(k, org.bukkit.Material.AIR); yield t == org.bukkit.Material.WATER || t == org.bukkit.Material.LAVA; }
          default -> null; });
  }

  static org.bukkit.entity.Player player(String name, org.bukkit.Location[] where, boolean[] flight) {
    java.util.UUID id = java.util.UUID.nameUUIDFromBytes(name.getBytes());
    org.bukkit.inventory.PlayerInventory inv = (org.bukkit.inventory.PlayerInventory) java.lang.reflect.Proxy.newProxyInstance(
        LobbyTest.class.getClassLoader(), new Class<?>[]{org.bukkit.inventory.PlayerInventory.class}, (o, m, a) -> null);
    return (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(LobbyTest.class.getClassLoader(), new Class<?>[]{org.bukkit.entity.Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUniqueId" -> id;
          case "getName" -> name;
          case "isOnline" -> true;
          case "getLocation" -> where[0].clone();
          case "teleport" -> { where[0] = ((org.bukkit.Location) a[0]).clone(); tps.add(where[0]); yield true; }
          case "sendRichMessage" -> { said.add(String.valueOf(a[0])); yield null; }
          case "sendPluginMessage" -> { sent.add(new String((byte[]) a[2], java.nio.charset.StandardCharsets.UTF_8)); yield null; }
          case "setAllowFlight" -> { flight[0] = (Boolean) a[0]; yield null; }
          case "getAllowFlight" -> flight[0];
          case "getInventory" -> inv;
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0];
          default -> null; });
  }

  static boolean saidHas(String part) { return said.stream().anyMatch(x -> x.contains(part)); }

  /** Bewegung von "from" nach "to" melden und die Position übernehmen. */
  static void move(Parkour pk, org.bukkit.entity.Player p, org.bukkit.Location[] where, org.bukkit.Location to) {
    org.bukkit.Location from = where[0];
    where[0] = to;
    pk.onMove(p, from, to);
  }

  /** Velocity schickt {"event":"setup"} → Lobby fragt den Assistenten-Stand ab (und öffnet dann das Menü). */
  static void setup() throws Exception {
    LobbyPlugin plugin = new LobbyPlugin();
    ProxyBridge br = new ProxyBridge(plugin);
    for (String f : new String[] {"bridge", "menus"}) {
      java.lang.reflect.Field fld = LobbyPlugin.class.getDeclaredField(f);
      fld.setAccessible(true);
      fld.set(plugin, f.equals("bridge") ? br : new Menus(plugin));
    }
    org.bukkit.Location[] at = {loc(0, 64, 0)};
    org.bukkit.entity.Player admin = player("Admin", at, new boolean[1]);
    sent.clear();
    br.receive(admin, "{\"event\":\"setup\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    check(sent.size() == 1 && sent.get(0).contains("\"action\":\"setup\""), "Assistent: Lobby fragt den Stand ab: " + sent);
  }

  static void parkour() throws Exception {
    world = (org.bukkit.World) java.lang.reflect.Proxy.newProxyInstance(LobbyTest.class.getClassLoader(), new Class<?>[]{org.bukkit.World.class},
        (o, m, a) -> m.getName().equals("getName") ? "world" : null);
    org.bukkit.Bukkit.testWorld = world;
    org.bukkit.Location.blocks = LobbyTest::block;
    LobbyPlugin plugin = new LobbyPlugin();
    java.lang.reflect.Field bf = LobbyPlugin.class.getDeclaredField("bridge");
    bf.setAccessible(true);
    bf.set(plugin, new ProxyBridge(plugin));
    File pf = Files.createTempDirectory("pk").resolve("parkour.json").toFile();
    Logger log = Logger.getLogger("pk");
    Parkour pk = new Parkour(plugin, pf, log);

    check(Parkour.time(83456).equals("1:23.45") && Parkour.time(5).equals("0:00.00") && Parkour.time(600_000).equals("10:00.00"), "Parkour: Zeitformat");
    check(Parkour.validName("Turm") && Parkour.validName("Große Runde 2") && !Parkour.validName("") && !Parkour.validName("<b>x"), "Parkour: Namen prüfen");
    check(Parkour.idOf(" Große  Runde ").equals("große-runde"), "Parkour: ID aus Namen");

    // Strecke anlegen: Start (0,64,0), CP1 (5,66,0), CP2 (10,68,0), Ziel (15,70,0)
    Parkour.Course c = pk.create("Turm", loc(0.3, 64, 0.7));
    check(blocks.get("0:64:0") == Parkour.START_PLATE && c.start.x() == 0.5 && c.start.z() == 0.5, "Start: goldene Druckplatte, Punkt in Blockmitte");
    pk.addCheckpoint(c, loc(5.5, 66, 0.5));
    pk.addCheckpoint(c, loc(10.5, 68, 0.5));
    blocks.put("15:70:0", org.bukkit.Material.WHITE_WOOL); // da liegt schon etwas (z. B. Teppich)
    String fin = pk.setFinish(c, loc(15.5, 70, 0.5));
    check(blocks.get("5:66:0") == Parkour.CHECKPOINT_PLATE && blocks.get("10:68:0") == Parkour.CHECKPOINT_PLATE
        && blocks.get("15:70:0") == org.bukkit.Material.WHITE_WOOL && fin.contains("kein Platz") && c.complete(),
        "Checkpoints: eiserne Platten; Ziel auf belegtem Block zählt trotzdem");
    String dup = null;
    try { pk.addCheckpoint(c, loc(0.9, 64.2, 0.1)); } catch (IllegalArgumentException e) { dup = e.getMessage(); }
    check(dup != null && dup.contains("Start"), "Kein zweiter Punkt auf dem Start: " + dup);
    String twice = null;
    try { pk.create("turm", loc(50, 64, 50)); } catch (IllegalArgumentException e) { twice = e.getMessage(); }
    check(twice != null, "Strecke mit gleichem Namen abgelehnt");
    check(c.effectiveFallY() == 60 && c.fallY == null, "Sturzhöhe automatisch: 4 unter dem tiefsten Punkt");

    // Lauf 1: Ann
    org.bukkit.Location[] at = {loc(-2, 64, 0)};
    boolean[] fly = {true};
    org.bukkit.entity.Player ann = player("Ann", at, fly);
    org.bukkit.Bukkit.testPlayers.add(ann);
    move(pk, ann, at, loc(0.5, 64, 0.5));
    check(pk.isRunning(ann) && !fly[0] && saidHas("gestartet"), "Start betreten: Uhr läuft, Doppelsprung aus");
    move(pk, ann, at, loc(10.5, 68, 0.5));
    check(pk.run(ann).next == 0 && saidHas("ausgelassen"), "Checkpoint übersprungen → Hinweis");
    move(pk, ann, at, loc(5.5, 66, 0.5));
    check(pk.run(ann).next == 1 && saidHas("Checkpoint 1/2"), "Checkpoint 1 erreicht");
    move(pk, ann, at, loc(7, 59.5, 0));
    check(pk.run(ann).fails == 1 && at[0].getBlockX() == 5 && at[0].getBlockY() == 66, "Sturz unter Y=60 → zurück zu Checkpoint 1");
    blocks.put("8:66:0", org.bukkit.Material.WATER);
    move(pk, ann, at, loc(8.5, 66, 0.5));
    check(pk.run(ann).fails == 2 && at[0].getBlockX() == 5, "Wasser → zurück zum Checkpoint");
    move(pk, ann, at, loc(15.5, 70, 0.5));
    check(pk.isRunning(ann) && saidHas("Erst alle Checkpoints"), "Ziel ohne alle Checkpoints zählt nicht");
    move(pk, ann, at, loc(10.5, 68, 0.5));
    pk.run(ann).startMs -= 42_310; // 42,31 s gelaufen
    move(pk, ann, at, loc(15.5, 70, 0.5));
    Parkour.Best best = c.records.get(ann.getUniqueId().toString());
    check(!pk.isRunning(ann) && best != null && Math.abs(best.ms() - 42_310) < 200 && saidHas("Ziel!"), "Ziel: Zeit gespeichert");
    check(saidHas("neuen Rekord") && sent.stream().anyMatch(x -> x.contains("\"action\":\"parkour\"") && x.contains("Turm")), "Rekord: Lobby-Nachricht und Meldung an Velocity (Discord)");

    // Lauf 2: langsamer → keine neue Bestzeit
    said.clear(); sent.clear();
    move(pk, ann, at, loc(0.5, 64, 0.5));
    move(pk, ann, at, loc(5.5, 66, 0.5));
    move(pk, ann, at, loc(10.5, 68, 0.5));
    pk.run(ann).startMs -= 60_000;
    move(pk, ann, at, loc(15.5, 70, 0.5));
    check(c.records.get(ann.getUniqueId().toString()).ms() == best.ms() && saidHas("Bestzeit: 0:42") && sent.isEmpty(), "Langsamer Lauf: Bestzeit bleibt, keine Rekordmeldung");

    // Ben ist schneller → neuer Rekord, Bestenliste sortiert
    org.bukkit.Location[] at2 = {loc(-2, 64, 0)};
    org.bukkit.entity.Player ben = player("Ben", at2, new boolean[] {true});
    move(pk, ben, at2, loc(0.5, 64, 0.5));
    move(pk, ben, at2, loc(5.5, 66, 0.5));
    move(pk, ben, at2, loc(10.5, 68, 0.5));
    pk.run(ben).startMs -= 30_000;
    move(pk, ben, at2, loc(15.5, 70, 0.5));
    check(c.record().name().equals("Ben") && c.top(10).size() == 2 && c.top(10).get(1).getValue().name().equals("Ann"), "Neuer Rekord von Ben, Ann auf Platz 2");
    String board = pk.boardText(c);
    check(board.contains("1. Ben") && board.contains("2. Ann") && board.contains("0:30"), "Bestenlisten-Hologramm: " + board.replace("\n", " | "));

    // Abbrechen: Teleport von außen, Hotbar
    move(pk, ann, at, loc(0.5, 64, 0.5));
    pk.onTeleport(ann);
    check(!pk.isRunning(ann) && saidHas("wegteleportiert"), "Teleport von außen beendet den Versuch");
    move(pk, ann, at, loc(1.5, 64, 0.5));
    move(pk, ann, at, loc(0.5, 64, 0.5));
    check(pk.onItem(ann, Parkour.ITEM_CHECKPOINT) && at[0].getBlockX() == 0, "Hotbar: zum Checkpoint (noch keiner → Start)");
    check(pk.onItem(ann, Parkour.ITEM_QUIT) && !pk.isRunning(ann) && !pk.onItem(ann, Parkour.ITEM_QUIT), "Hotbar: Aufgeben");

    // Geschlossene Strecke
    pk.setEnabled(c, false);
    move(pk, ann, at, loc(1.5, 64, 0.5));
    move(pk, ann, at, loc(0.5, 64, 0.5));
    check(!pk.isRunning(ann) && saidHas("geschlossen"), "Geschlossene Strecke startet nicht");
    pk.setEnabled(c, true);
    pk.setFallY(c, 50.0);
    check(c.effectiveFallY() == 50, "Sturzhöhe von Hand");

    // Speichern & Laden
    Parkour pk2 = new Parkour(plugin, pf, log);
    Parkour.Course c2 = pk2.courses.get("turm");
    check(c2 != null && c2.checkpoints.size() == 2 && c2.finish != null && c2.records.size() == 2 && c2.fallY == 50.0
        && c2.record().name().equals("Ben"), "parkour.json übersteht einen Neustart");

    // Checkpoint entfernen, Strecke löschen
    pk.removeLastCheckpoint(c);
    check(c.checkpoints.size() == 1 && blocks.get("10:68:0") == org.bukkit.Material.AIR, "Letzten Checkpoint entfernt (Platte weg)");
    pk.delete(c);
    check(pk.courses.isEmpty() && blocks.get("0:64:0") == org.bukkit.Material.AIR && blocks.get("5:66:0") == org.bukkit.Material.AIR
        && blocks.get("15:70:0") == org.bukkit.Material.WHITE_WOOL, "Strecke gelöscht: nur eigene Platten entfernt");
  }
}
