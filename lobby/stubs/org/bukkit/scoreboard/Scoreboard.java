package org.bukkit.scoreboard;
public interface Scoreboard {
  default Objective registerNewObjective(String name, Criteria criteria, net.kyori.adventure.text.Component displayName) { throw new UnsupportedOperationException(); }
  void resetScores(String entry);
}
