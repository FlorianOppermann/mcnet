package org.bukkit;
import java.util.List;
/** Test-Ersatz: Scheduler führt "später" sofort aus, Online-Spieler aus testPlayers. */
public final class Bukkit {
  public static final java.util.List<org.bukkit.entity.Player> testPlayers = new java.util.ArrayList<>();
  public static org.bukkit.scheduler.BukkitScheduler getScheduler() {
    return (org.bukkit.scheduler.BukkitScheduler) java.lang.reflect.Proxy.newProxyInstance(Bukkit.class.getClassLoader(),
        new Class<?>[] {org.bukkit.scheduler.BukkitScheduler.class}, (o, m, a) -> {
          if (m.getName().equals("runTask") || m.getName().equals("runTaskLater")) { ((Runnable) a[1]).run(); }
          return null; });
  }
  public static org.bukkit.plugin.PluginManager getPluginManager() { throw new UnsupportedOperationException(); }
  public static org.bukkit.plugin.messaging.Messenger getMessenger() { throw new UnsupportedOperationException(); }
  public static java.util.Collection<? extends org.bukkit.entity.Player> getOnlinePlayers() { return testPlayers; }
  public static org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() { throw new UnsupportedOperationException(); }
  public static List<World> getWorlds() { return List.of(); }
  public static World testWorld;
  public static World getWorld(String name) { return testWorld != null && testWorld.getName().equals(name) ? testWorld : null; }
  public static OfflinePlayer getOfflinePlayer(String name) { throw new UnsupportedOperationException(); }
  public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder owner, int size, net.kyori.adventure.text.Component title) { throw new UnsupportedOperationException(); }
}
