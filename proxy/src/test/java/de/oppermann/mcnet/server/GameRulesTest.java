package de.oppermann.mcnet.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.UserException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Spielregeln über RCON: alte und neue Namen, umgedrehte Regeln, Prüfung der Werte. */
class GameRulesTest {

  /** Ein Fake-Server, der Spielregeln mit alten oder neuen Namen kennt. */
  private static final class FakeServer implements GameRules.Rcon {
    final boolean modern;
    final Map<String, String> values = new HashMap<>();
    final List<String> sent = new ArrayList<>();
    String difficulty = "normal";

    FakeServer(boolean modern) {
      this.modern = modern;
      for (de.oppermann.mcnet.common.GameRuleTable.Rule r : GameRules.RULES) {
        String n = modern ? r.modern() : r.legacy();
        if (n != null) {
          values.put(n, r.invertedLegacy() && !modern ? "false" : r.fallback());
        }
      }
    }

    @Override
    public List<String> run(ManagedServer s, List<String> commands) {
      List<String> out = new ArrayList<>();
      for (String c : commands) {
        sent.add(c);
        String[] p = c.split(" ");
        if (p[0].equals("difficulty")) {
          if (p.length > 1) {
            difficulty = p[1];
            out.add("The difficulty has been set to " + p[1]);
          } else {
            out.add("The difficulty is " + difficulty.substring(0, 1).toUpperCase() + difficulty.substring(1));
          }
        } else if (p[0].equals("gamerule")) {
          if (!values.containsKey(p[1])) {
            out.add("Incorrect argument for command");
          } else if (p.length > 2) {
            values.put(p[1], p[2]);
            out.add("Gamerule " + p[1] + " is now set to: " + p[2]);
          } else {
            out.add("Gamerule " + p[1] + " is currently set to: " + values.get(p[1]));
          }
        } else {
          out.add("ok");
        }
      }
      return out;
    }
  }

  private static ManagedServer server() {
    ManagedServer s = new ManagedServer("test", ServerType.PAPER, "26.3", "2G", "admin", 1);
    s.running = true;
    return s;
  }

  @Test
  void readsModernServers() throws Exception {
    FakeServer f = new FakeServer(true);
    GameRules gr = new GameRules(f);
    Map<String, Object> d = gr.read(server());
    assertEquals("normal", d.get("difficulty"));
    List<Object> rules = Json.arr(d.get("rules"));
    assertTrue(rules.stream().anyMatch(o -> "pvp".equals(Json.obj(o).get("id"))));
    assertTrue(rules.stream().noneMatch(o -> "fire_tick".equals(Json.obj(o).get("id"))), "fire_tick gibt es nur alt");
    gr.set(server(), "keep_inventory", "an");
    assertEquals("true", f.values.get("keep_inventory"));
  }

  @Test
  void usesLegacyNamesAndInvertsRaids() throws Exception {
    FakeServer f = new FakeServer(false);
    GameRules gr = new GameRules(f);
    gr.set(server(), "raids", "false");
    assertEquals("true", f.values.get("disableRaids"), "Überfälle aus = disableRaids true");
    gr.set(server(), "keepInventory", "true");
    assertEquals("true", f.values.get("keepInventory"));
    Map<String, Object> d = gr.read(server());
    Map<String, Object> raids = Json.arr(d.get("rules")).stream().map(Json::obj)
        .filter(m -> "raids".equals(m.get("id"))).findFirst().orElseThrow();
    assertEquals("false", raids.get("value"));
    assertThrows(UserException.class, () -> gr.set(server(), "pvp", "true"), "pvp gibt es alt nicht als Spielregel");
  }

  @Test
  void validatesValues() {
    GameRules gr = new GameRules(new FakeServer(true));
    assertThrows(UserException.class, () -> gr.set(server(), "random_tick_speed", "5000"));
    assertThrows(UserException.class, () -> gr.set(server(), "keep_inventory", "vielleicht"));
    assertThrows(UserException.class, () -> gr.set(server(), "nope", "1"));
    assertThrows(UserException.class, () -> gr.difficulty(server(), "nightmare"));
    ManagedServer stopped = server();
    stopped.running = false;
    assertThrows(UserException.class, () -> gr.read(stopped));
  }

  @Test
  void parsesServerAnswers() {
    assertEquals("3", GameRules.parseValue("Gamerule minecraft:random_tick_speed is currently set to: 3"));
    assertEquals("false", GameRules.parseValue("Gamerule keepInventory is currently set to: false"));
    assertEquals(null, GameRules.parseValue("Incorrect argument for command"));
    assertEquals("hard", GameRules.parseDifficulty("The difficulty is Hard"));
  }
}
