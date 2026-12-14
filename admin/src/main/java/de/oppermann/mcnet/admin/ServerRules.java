package de.oppermann.mcnet.admin;

import de.oppermann.mcnet.common.GameRuleTable;
import de.oppermann.mcnet.common.GameRuleTable.Rule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

/**
 * Spielregeln, Schwierigkeit, Zeit und Wetter dieses Servers – über dieselben Befehle wie mcnet per RCON
 * ("gamerule …", "difficulty …"), damit es auf jeder Paper-Version mit alten und neuen Regelnamen geht.
 * Läuft im Hauptthread.
 */
public final class ServerRules {

  private Boolean modern;

  /** Befehl als Konsole ausführen und die Rückmeldung als Text liefern. */
  static String run(String command) {
    StringBuilder out = new StringBuilder();
    CommandSender sender = Bukkit.createCommandSender(c -> {
      if (!out.isEmpty()) {
        out.append('\n');
      }
      out.append(PlainTextComponentSerializer.plainText().serialize(c));
    });
    Bukkit.dispatchCommand(sender, command);
    return out.toString();
  }

  /** Neue Regelnamen (ab 1.21.11)? Einmal ausprobieren und merken. */
  boolean modern() {
    if (modern == null) {
      modern = GameRuleTable.parseValue(run("gamerule random_tick_speed")) != null;
    }
    return modern;
  }

  /** Eine Regel mit ihrem aktuellen Wert (so, wie das Menü ihn zeigt). */
  public record Value(Rule rule, String value) {
  }

  public String difficulty() {
    return GameRuleTable.parseDifficulty(run("difficulty"));
  }

  public List<Value> read() {
    boolean m = modern();
    List<Value> out = new ArrayList<>();
    for (Rule r : GameRuleTable.RULES) {
      String n = r.name(m);
      if (n == null) {
        continue;
      }
      String raw = GameRuleTable.parseValue(run("gamerule " + n));
      if (raw == null) {
        continue;
      }
      out.add(new Value(r, !m && r.invertedLegacy() ? String.valueOf(!Boolean.parseBoolean(raw)) : raw));
    }
    return out;
  }

  /** Setzt eine Regel; liefert null bei Erfolg, sonst die Fehlermeldung des Servers. */
  public String set(Rule r, String value) {
    boolean m = modern();
    String n = r.name(m);
    if (n == null) {
      return r.id();
    }
    String sent = !m && r.invertedLegacy() ? String.valueOf(!Boolean.parseBoolean(value)) : value;
    String res = run("gamerule " + n + " " + sent);
    return GameRuleTable.isError(res) ? res : null;
  }

  /** "difficulty hard", "time set day", "weather clear" – null bei Erfolg, sonst die Fehlermeldung. */
  public String command(String command) {
    String res = run(command);
    return GameRuleTable.isError(res) ? res : null;
  }

  /** Für die Anzeige: Regel-ID → Wert. */
  public Map<String, String> asMap() {
    Map<String, String> m = new LinkedHashMap<>();
    for (Value v : read()) {
      m.put(v.rule().id(), v.value());
    }
    return m;
  }
}
