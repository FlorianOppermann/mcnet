package de.oppermann.mcnet.lobby.world;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** NPCs, Portale, Orte: Ziele lesen, speichern/laden, Bestenlisten-Text. */
class LobbyObjectsTest {

  @Test
  void parsesTargets() {
    assertTrue(LobbyObjects.Target.parse("server:De2").id().equals("server:de2"), "Ziel wird normalisiert");
    boolean rejected = false;
    try {
      LobbyObjects.Target.parse("foo:x");
    } catch (IllegalArgumentException e) {
      rejected = true;
    }
    assertTrue(rejected, "unbekannte Zielart abgelehnt");
  }

  @Test
  void savesAndLoadsObjects() throws Exception {
    File f = Files.createTempDirectory("lo").resolve("objects.json").toFile();
    Logger log = Logger.getLogger("test");
    LobbyObjects o = new LobbyObjects(f, log);
    LobbyObjects.Npc n = new LobbyObjects.Npc();
    n.id = o.newId("npc");
    n.loc = new LobbyObjects.Loc("world", 1.5, 64, -3.5, 90f, 0f);
    n.skin = "PixHD";
    n.target = LobbyObjects.Target.parse("server:de2");
    o.npcs.put(n.id, n);
    LobbyObjects.Portal p = new LobbyObjects.Portal();
    p.id = o.newId("portal");
    p.world = "world";
    p.x1 = 1;
    p.y1 = 64;
    p.z1 = 1;
    p.x2 = 3;
    p.y2 = 66;
    p.z2 = 1;
    p.target = LobbyObjects.Target.parse("warp:parkour");
    o.portals.put(p.id, p);
    o.warps.put("parkour", new LobbyObjects.Loc("world", 10, 70, 10, 0f, 0f));
    o.save();

    LobbyObjects o2 = new LobbyObjects(f, log);
    assertTrue(o2.npcs.get("npc1").skin.equals("PixHD") && o2.npcs.get("npc1").loc.yaw() == 90f
        && o2.portals.get("portal2").y2 == 66 && o2.warps.containsKey("parkour"), "Roundtrip " + Files.readString(f.toPath()));
    assertTrue(o2.newId("npc").equals("npc3"), "IDs zählen weiter");
  }

  @Test
  void formatsLeaderboard() {
    String bt = WorldObjects.boardText(List.of(Map.of("name", "Flo", "text", "2 h"), Map.of("name", "T<o>m", "text", "5 min")));
    assertTrue(bt.contains("1. Flo") && bt.contains("2 h") && bt.contains("2. T\\<o>m") && !bt.contains("noch keine"),
        "Bestenlisten-Text " + bt);
    assertTrue(WorldObjects.boardText(List.of()).contains("noch keine Daten"), "leere Bestenliste");
    assertTrue(WorldObjects.boardText("Mob-Kills – diese Woche", List.of(Map.of("name", "Mia", "text", "30")))
        .contains("Mob-Kills – diese Woche</gray>"), "Bestenliste mit wechselndem Titel");
  }
}
