package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.Json;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;

/** Seitenleiste (Scoreboard) und Tablist-Kopf/-Fuß mit Netzwerk-Status. */
public final class Hud {

  private Scoreboard board;
  private Objective objective;
  private int lastLines;
  private String header = "<aqua><b>mcnet</b></aqua>";
  private String footer = "<gray>Kompass oder /menu · /find \\<spieler></gray>";

  public void init() {
    board = Bukkit.getScoreboardManager().getNewScoreboard();
    objective = board.registerNewObjective("mcnet", Criteria.DUMMY, Text.mm("<aqua><b>mcnet</b>"));
    objective.setDisplaySlot(DisplaySlot.SIDEBAR);
    objective.numberFormat(NumberFormat.blank());
  }

  public void show(Player p) {
    if (board != null) {
      p.setScoreboard(board);
    }
    p.sendPlayerListHeaderAndFooter(Text.mm(header), Text.mm(footer));
  }

  /** Mit den Daten der "servers"-Antwort von Velocity aktualisieren. */
  public void update(Map<String, Object> data) {
    if (board == null) {
      return;
    }
    Object online = data.getOrDefault("online", 0);
    List<String> lines = new ArrayList<>();
    lines.add("<gray>Online: <white>" + online);
    lines.add("");
    lines.add("<gold>Server");
    int shown = 0;
    int sleeping = 0;
    for (Object o : Json.arr(data.get("servers"))) {
      Map<String, Object> s = Json.obj(o);
      String st = String.valueOf(s.get("status"));
      if (st.equals("running") && shown < 8) {
        lines.add("<green>● <white>" + s.get("name") + " <gray>" + s.get("players"));
        shown++;
      } else if (st.equals("starting") && shown < 8) {
        lines.add("<yellow>◐ <white>" + s.get("name"));
        shown++;
      } else {
        sleeping++;
      }
    }
    if (shown == 0) {
      lines.add("<dark_gray>gerade keiner an");
    }
    if (sleeping > 0) {
      lines.add("<dark_gray>+ " + sleeping + " schlafend");
    }
    if (data.get("hostFreeMb") instanceof Number n) {
      lines.add(" ");
      lines.add(String.format(java.util.Locale.GERMANY, "<gray>RAM frei: <white>%.1f GB", n.doubleValue() / 1024));
    }
    lines.add("  ");
    lines.add("<aqua>/menu");
    for (int i = 0; i < lines.size(); i++) {
      Score sc = objective.getScore("l" + i);
      sc.setScore(lines.size() - i);
      sc.customName(Text.mm(lines.get(i)));
    }
    for (int i = lines.size(); i < lastLines; i++) {
      board.resetScores("l" + i);
    }
    lastLines = lines.size();
    header = "<aqua><b>mcnet</b></aqua>\n<gray>" + online + " Spieler im Netzwerk · " + shown + " Server laufen";
    for (Player p : Bukkit.getOnlinePlayers()) {
      p.sendPlayerListHeaderAndFooter(Text.mm(header), Text.mm(footer));
    }
  }
}
