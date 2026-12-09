package org.bukkit.entity;
public interface Player extends HumanEntity, org.bukkit.OfflinePlayer, org.bukkit.plugin.messaging.PluginMessageRecipient {
  boolean getAllowFlight(); void setScoreboard(org.bukkit.scoreboard.Scoreboard scoreboard); void setAllowFlight(boolean flight); void setFlying(boolean value);
  java.util.UUID getUniqueId(); boolean isOnline(); boolean isFlying();
  default void playSound(org.bukkit.Location location, org.bukkit.Sound sound, float volume, float pitch) { throw new UnsupportedOperationException(); }
}
