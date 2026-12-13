package de.oppermann.mcnet.lobby.parkour;

import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.Json;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Parkour ohne Server: Welt, Spieler und Bukkit-Server sind Attrappen (dynamische Proxys),
 * Blöcke liegen in einer Map. Läuft wie jede Testklasse in einer eigenen JVM (Bukkit.setServer geht nur einmal).
 */
class ParkourTest {

  static final List<Player> online = new ArrayList<>();
  static World world;

  /** Das Lobby-Plugin, wie der Parkour es sieht: nur Bridge-Nachrichten werden mitgeschrieben. */
  static final ParkourHost host = new ParkourHost() {
    @Override
    public Plugin plugin() {
      return null;
    }

    @Override
    public boolean isBuilder(Player p) {
      return false;
    }

    @Override
    public void restoreItems(Player p) {
    }

    @Override
    public void later(Runnable task, long ticks) {
      task.run();
    }

    @Override
    public void sendToProxy(Player p, String action, Map<String, Object> params) {
      Map<String, Object> msg = new HashMap<>(params);
      msg.put("action", action);
      sent.add(de.oppermann.mcnet.common.Json.write(msg));
    }

    @Override
    public void giveRunItems(Player p) {
      // Gegenstände bräuchten einen echten Server (ItemFactory)
    }
  };

  /** Antwort für nicht nachgebaute Methoden: null bzw. 0/false für primitive Rückgabetypen. */
  static Object fallback(java.lang.reflect.Method m) {
    Class<?> t = m.getReturnType();
    if (t == boolean.class) {
      return false;
    }
    if (t == int.class || t == long.class || t == short.class || t == byte.class) {
      return t == long.class ? 0L : t == int.class ? 0 : t == short.class ? (short) 0 : (byte) 0;
    }
    if (t == double.class || t == float.class) {
      return t == double.class ? 0d : 0f;
    }
    return null;
  }

  @BeforeAll
  static void fakeServer() {
    world = (World) Proxy.newProxyInstance(ParkourTest.class.getClassLoader(), new Class<?>[] {World.class},
        (o, m, a) -> switch (m.getName()) {
          case "getName" -> "world";
          case "getBlockAt" -> a.length == 1 ? block((Location) a[0])
              : block(new Location(world, (Integer) a[0], (Integer) a[1], (Integer) a[2]));
          case "hashCode" -> 1;
          case "equals" -> o == a[0];
          default -> fallback(m);
        });
    BukkitScheduler scheduler = (BukkitScheduler) Proxy.newProxyInstance(ParkourTest.class.getClassLoader(),
        new Class<?>[] {BukkitScheduler.class}, (o, m, a) -> fallback(m));
    Server server = (Server) Proxy.newProxyInstance(ParkourTest.class.getClassLoader(), new Class<?>[] {Server.class},
        (o, m, a) -> switch (m.getName()) {
          case "getScheduler" -> scheduler;
          case "getOnlinePlayers" -> online;
          case "getWorld" -> "world".equals(a[0]) ? world : null;
          case "getLogger" -> Logger.getLogger("server");
          case "getName", "getVersion", "getBukkitVersion" -> "test";
          case "hashCode" -> 2;
          case "equals" -> o == a[0];
          default -> fallback(m);
        });
    // Bukkit.setServer() fragt nach Build-Infos eines echten Servers – den Server direkt eintragen
    try {
      java.lang.reflect.Field field = Bukkit.class.getDeclaredField("server");
      field.setAccessible(true);
      field.set(null, server);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  static final Map<String, Material> blocks = new HashMap<>();
  static final List<String> said = new ArrayList<>();
  static final List<String> sent = new ArrayList<>();
  static final List<Location> tps = new ArrayList<>();

  static Location loc(double x, double y, double z) { return new Location(world, x, y, z, 90f, 0f); }

  static Block block(Location l) {
    String k = l.getBlockX() + ":" + l.getBlockY() + ":" + l.getBlockZ();
    return (Block) java.lang.reflect.Proxy.newProxyInstance(ParkourTest.class.getClassLoader(), new Class<?>[]{Block.class},
        (o, m, a) -> switch (m.getName()) {
          case "getType" -> blocks.getOrDefault(k, Material.AIR);
          case "setType" -> { blocks.put(k, (Material) a[0]); yield null; }
          case "isEmpty" -> blocks.getOrDefault(k, Material.AIR) == Material.AIR;
          case "isLiquid" -> { Material t = blocks.getOrDefault(k, Material.AIR); yield t == Material.WATER || t == Material.LAVA; }
          default -> fallback(m); });
  }

  static Player player(String name, Location[] where, boolean[] flight) {
    UUID id = UUID.nameUUIDFromBytes(name.getBytes());
    org.bukkit.inventory.PlayerInventory inv = (org.bukkit.inventory.PlayerInventory) java.lang.reflect.Proxy.newProxyInstance(
        ParkourTest.class.getClassLoader(), new Class<?>[]{org.bukkit.inventory.PlayerInventory.class}, (o, m, a) -> fallback(m));
    return (Player) java.lang.reflect.Proxy.newProxyInstance(ParkourTest.class.getClassLoader(), new Class<?>[]{Player.class},
        (o, m, a) -> switch (m.getName()) {
          case "getUniqueId" -> id;
          case "getName" -> name;
          case "isOnline" -> true;
          case "getLocation" -> where[0].clone();
          case "teleport" -> { where[0] = ((Location) a[0]).clone(); tps.add(where[0]); yield true; }
          case "sendRichMessage" -> { said.add(String.valueOf(a[0])); yield null; }
          case "sendPluginMessage" -> { sent.add(new String((byte[]) a[2], java.nio.charset.StandardCharsets.UTF_8)); yield null; }
          case "setAllowFlight" -> { flight[0] = (Boolean) a[0]; yield null; }
          case "getAllowFlight" -> flight[0];
          case "getInventory" -> inv;
          case "hashCode" -> id.hashCode(); case "equals" -> o == a[0];
          default -> fallback(m); });
  }

  static boolean saidHas(String part) { return said.stream().anyMatch(x -> x.contains(part)); }

  /** Bewegung von "from" nach "to" melden und die Position übernehmen. */
  static void move(Parkour pk, Player p, Location[] where, Location to) {
    Location from = where[0];
    where[0] = to;
    pk.onMove(p, from, to);
  }

  @Test
  void formatsAndValidates() {
    assertTrue(Parkour.time(83456).equals("1:23.45") && Parkour.time(5).equals("0:00.00")
        && Parkour.time(600_000).equals("10:00.00"), "Zeitformat");
    assertTrue(Parkour.validName("Turm") && Parkour.validName("Große Runde 2") && !Parkour.validName("")
        && !Parkour.validName("<b>x"), "Namen prüfen");
    assertTrue(Parkour.idOf(" Große  Runde ").equals("große-runde"), "ID aus Namen");
  }

  @Test
  void runsCoursesAndKeepsRecords() throws Exception {
    File pf = Files.createTempDirectory("pk").resolve("parkour.json").toFile();
    Logger log = Logger.getLogger("pk");
    Parkour pk = new Parkour(host, pf, log);

    // Strecke anlegen: Start (0,64,0), CP1 (5,66,0), CP2 (10,68,0), Ziel (15,70,0)
    Parkour.Course c = pk.create("Turm", loc(0.3, 64, 0.7));
    assertTrue(blocks.get("0:64:0") == Parkour.START_PLATE && c.start.x() == 0.5 && c.start.z() == 0.5, "Start: goldene Druckplatte, Punkt in Blockmitte");
    pk.addCheckpoint(c, loc(5.5, 66, 0.5));
    pk.addCheckpoint(c, loc(10.5, 68, 0.5));
    blocks.put("15:70:0", Material.WHITE_WOOL); // da liegt schon etwas (z. B. Teppich)
    String fin = pk.setFinish(c, loc(15.5, 70, 0.5));
    assertTrue(blocks.get("5:66:0") == Parkour.CHECKPOINT_PLATE && blocks.get("10:68:0") == Parkour.CHECKPOINT_PLATE
        && blocks.get("15:70:0") == Material.WHITE_WOOL && fin.contains("kein Platz") && c.complete(),
        "Checkpoints: eiserne Platten; Ziel auf belegtem Block zählt trotzdem");
    String dup = null;
    try { pk.addCheckpoint(c, loc(0.9, 64.2, 0.1)); } catch (IllegalArgumentException e) { dup = e.getMessage(); }
    assertTrue(dup != null && dup.contains("Start"), "Kein zweiter Punkt auf dem Start: " + dup);
    String twice = null;
    try { pk.create("turm", loc(50, 64, 50)); } catch (IllegalArgumentException e) { twice = e.getMessage(); }
    assertTrue(twice != null, "Strecke mit gleichem Namen abgelehnt");
    assertTrue(c.effectiveFallY() == 60 && c.fallY == null, "Sturzhöhe automatisch: 4 unter dem tiefsten Punkt");

    // Lauf 1: Ann
    Location[] at = {loc(-2, 64, 0)};
    boolean[] fly = {true};
    Player ann = player("Ann", at, fly);
    online.add(ann);
    move(pk, ann, at, loc(0.5, 64, 0.5));
    assertTrue(pk.isRunning(ann) && !fly[0] && saidHas("gestartet"), "Start betreten: Uhr läuft, Doppelsprung aus");
    move(pk, ann, at, loc(10.5, 68, 0.5));
    assertTrue(pk.run(ann).next == 0 && saidHas("ausgelassen"), "Checkpoint übersprungen → Hinweis");
    move(pk, ann, at, loc(5.5, 66, 0.5));
    assertTrue(pk.run(ann).next == 1 && saidHas("Checkpoint 1/2"), "Checkpoint 1 erreicht");
    move(pk, ann, at, loc(7, 59.5, 0));
    assertTrue(pk.run(ann).fails == 1 && at[0].getBlockX() == 5 && at[0].getBlockY() == 66, "Sturz unter Y=60 → zurück zu Checkpoint 1");
    blocks.put("8:66:0", Material.WATER);
    move(pk, ann, at, loc(8.5, 66, 0.5));
    assertTrue(pk.run(ann).fails == 2 && at[0].getBlockX() == 5, "Wasser → zurück zum Checkpoint");
    move(pk, ann, at, loc(15.5, 70, 0.5));
    assertTrue(pk.isRunning(ann) && saidHas("Erst alle Checkpoints"), "Ziel ohne alle Checkpoints zählt nicht");
    move(pk, ann, at, loc(10.5, 68, 0.5));
    pk.run(ann).startMs -= 42_310; // 42,31 s gelaufen
    move(pk, ann, at, loc(15.5, 70, 0.5));
    Parkour.Best best = c.records.get(ann.getUniqueId().toString());
    assertTrue(!pk.isRunning(ann) && best != null && Math.abs(best.ms() - 42_310) < 200 && saidHas("Ziel!"), "Ziel: Zeit gespeichert");
    assertTrue(saidHas("neuen Rekord") && sent.stream().anyMatch(x -> x.contains("\"action\":\"parkour\"") && x.contains("Turm")), "Rekord: Lobby-Nachricht und Meldung an Velocity (Discord)");

    // Lauf 2: langsamer → keine neue Bestzeit
    said.clear(); sent.clear();
    move(pk, ann, at, loc(0.5, 64, 0.5));
    move(pk, ann, at, loc(5.5, 66, 0.5));
    move(pk, ann, at, loc(10.5, 68, 0.5));
    pk.run(ann).startMs -= 60_000;
    move(pk, ann, at, loc(15.5, 70, 0.5));
    assertTrue(c.records.get(ann.getUniqueId().toString()).ms() == best.ms() && saidHas("Bestzeit: 0:42") && sent.isEmpty(), "Langsamer Lauf: Bestzeit bleibt, keine Rekordmeldung");

    // Ben ist schneller → neuer Rekord, Bestenliste sortiert
    Location[] at2 = {loc(-2, 64, 0)};
    Player ben = player("Ben", at2, new boolean[] {true});
    move(pk, ben, at2, loc(0.5, 64, 0.5));
    move(pk, ben, at2, loc(5.5, 66, 0.5));
    move(pk, ben, at2, loc(10.5, 68, 0.5));
    pk.run(ben).startMs -= 30_000;
    move(pk, ben, at2, loc(15.5, 70, 0.5));
    assertTrue(c.record().name().equals("Ben") && c.top(10).size() == 2 && c.top(10).get(1).getValue().name().equals("Ann"), "Neuer Rekord von Ben, Ann auf Platz 2");
    String board = pk.boardText(c);
    assertTrue(board.contains("1. Ben") && board.contains("2. Ann") && board.contains("0:30"), "Bestenlisten-Hologramm: " + board.replace("\n", " | "));

    // Abbrechen: Teleport von außen, Hotbar
    move(pk, ann, at, loc(0.5, 64, 0.5));
    pk.onTeleport(ann);
    assertTrue(!pk.isRunning(ann) && saidHas("wegteleportiert"), "Teleport von außen beendet den Versuch");
    move(pk, ann, at, loc(1.5, 64, 0.5));
    move(pk, ann, at, loc(0.5, 64, 0.5));
    assertTrue(pk.onItem(ann, Parkour.ITEM_CHECKPOINT) && at[0].getBlockX() == 0, "Hotbar: zum Checkpoint (noch keiner → Start)");
    assertTrue(pk.onItem(ann, Parkour.ITEM_QUIT) && !pk.isRunning(ann) && !pk.onItem(ann, Parkour.ITEM_QUIT), "Hotbar: Aufgeben");

    // Geschlossene Strecke
    pk.setEnabled(c, false);
    move(pk, ann, at, loc(1.5, 64, 0.5));
    move(pk, ann, at, loc(0.5, 64, 0.5));
    assertTrue(!pk.isRunning(ann) && saidHas("geschlossen"), "Geschlossene Strecke startet nicht");
    pk.setEnabled(c, true);
    pk.setFallY(c, 50.0);
    assertTrue(c.effectiveFallY() == 50, "Sturzhöhe von Hand");

    // Speichern & Laden
    Parkour pk2 = new Parkour(host, pf, log);
    Parkour.Course c2 = pk2.courses.get("turm");
    assertTrue(c2 != null && c2.checkpoints.size() == 2 && c2.finish != null && c2.records.size() == 2 && c2.fallY == 50.0
        && c2.record().name().equals("Ben"), "parkour.json übersteht einen Neustart");

    // Checkpoint entfernen, Strecke löschen
    pk.removeLastCheckpoint(c);
    assertTrue(c.checkpoints.size() == 1 && blocks.get("10:68:0") == Material.AIR, "Letzten Checkpoint entfernt (Platte weg)");
    pk.delete(c);
    assertTrue(pk.courses.isEmpty() && blocks.get("0:64:0") == Material.AIR && blocks.get("5:66:0") == Material.AIR
        && blocks.get("15:70:0") == Material.WHITE_WOOL, "Strecke gelöscht: nur eigene Platten entfernt");
  }
}
