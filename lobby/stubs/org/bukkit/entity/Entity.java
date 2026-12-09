package org.bukkit.entity;
import org.bukkit.Location;
public interface Entity extends org.bukkit.command.CommandSender {
  Location getLocation(); boolean teleport(Location location); void setVelocity(org.bukkit.util.Vector v); boolean isOnGround(); void setFallDistance(float d);
  java.util.UUID getUniqueId();
  org.bukkit.World getWorld(); void setRotation(float yaw, float pitch); void remove(); boolean isValid(); void setPersistent(boolean p);
  java.util.Set<String> getScoreboardTags(); boolean addScoreboardTag(String tag); void setInvulnerable(boolean f); void setSilent(boolean f); void setGravity(boolean g);
}
