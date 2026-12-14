package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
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
  private static final String BRAND = "<aqua><b>mcnet</b></aqua>"; // i18n-ignore (Markenname)
  private Object online;
  private Object shown;

  public void init() {
    board = Bukkit.getScoreboardManager().getNewScoreboard();
    objective = board.registerNewObjective("mcnet", Criteria.DUMMY, Text.mm("<aqua><b>mcnet</b>")); // i18n-ignore
    objective.setDisplaySlot(DisplaySlot.SIDEBAR);
    objective.numberFormat(NumberFormat.blank());
  }

  public void show(Player p) {
    if (board != null) {
      p.setScoreboard(board);
    }
    tabList(p);
  }

  /** Mit den Daten der "servers"-Antwort von Velocity aktualisieren. */
  public void update(Map<String, Object> data) {
    if (board == null) {
      return;
    }
    Object online = data.getOrDefault("online", 0);
    List<String> lines = new ArrayList<>();
    lines.add(I18n.tr("hud.online", "online", online));
    lines.add("");
    lines.add(I18n.tr("hud.server"));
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
      lines.add(I18n.tr("hud.gerade_keiner_an"));
    }
    if (sleeping > 0) {
      lines.add("<dark_gray>+ " + sleeping + " schlafend");
    }
    if (data.get("hostFreeMb") instanceof Number n) {
      lines.add(" ");
      lines.add(String.format(java.util.Locale.GERMANY, I18n.tr("hud.ram_frei_1f_gb"), n.doubleValue() / 1024));
    }
    lines.add("  ");
    lines.add(I18n.tr("hud.menu"));
    for (int i = 0; i < lines.size(); i++) {
      Score sc = objective.getScore("l" + i);
      sc.setScore(lines.size() - i);
      sc.customName(Text.mm(lines.get(i)));
    }
    for (int i = lines.size(); i < lastLines; i++) {
      board.resetScores("l" + i);
    }
    lastLines = lines.size();
    this.online = online;
    this.shown = shown;
    for (Player p : Bukkit.getOnlinePlayers()) {
      tabList(p);
    }
  }

  /** Kopf und Fuß der Tab-Liste – pro Spieler in seiner Sprache. */
  private void tabList(Player p) {
    Lang.run(p, () -> p.sendPlayerListHeaderAndFooter(
        Text.mm(online == null ? BRAND : I18n.tr("hud.mcnet_spieler_im_netzwerk_server", "online", online, "shown", shown)),
        Text.mm(I18n.tr("hud.kompass_oder_menu_find"))));
  }
}
