package org.bukkit;
import org.bukkit.entity.Entity;
public interface World {
  Location getSpawnLocation(); void setTime(long time); void setStorm(boolean s); void setThundering(boolean t); int getMinHeight(); String getName();
  java.util.List<Entity> getEntities(); java.util.List<org.bukkit.entity.Player> getPlayers();
  default <T extends Entity> T spawn(Location location, Class<T> clazz, java.util.function.Consumer<? super T> function) { throw new UnsupportedOperationException(); }
}
