package org.bukkit.block;
public interface Block {
  org.bukkit.Material getType(); void setType(org.bukkit.Material type, boolean applyPhysics); boolean isEmpty(); boolean isLiquid();
  org.bukkit.Location getLocation(); int getX(); int getY(); int getZ(); org.bukkit.World getWorld();
}
