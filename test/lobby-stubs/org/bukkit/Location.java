package org.bukkit;
/** Test-Ersatz: funktionierende Location, Blöcke kommen aus Location.blocks. */
public class Location {
  public static java.util.function.Function<Location, org.bukkit.block.Block> blocks = l -> null;
  private final World world; private double x, y, z; private final float yaw, pitch;
  public Location(World world, double x, double y, double z, float yaw, float pitch) { this.world = world; this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; }
  public World getWorld() { return world; }
  public double getX() { return x; } public double getY() { return y; } public double getZ() { return z; }
  public float getYaw() { return yaw; } public float getPitch() { return pitch; }
  public int getBlockX() { return (int) Math.floor(x); } public int getBlockY() { return (int) Math.floor(y); } public int getBlockZ() { return (int) Math.floor(z); }
  public Location clone() { return new Location(world, x, y, z, yaw, pitch); }
  public Location add(double dx, double dy, double dz) { x += dx; y += dy; z += dz; return this; }
  public double distanceSquared(Location o) { double a = x - o.x, b = y - o.y, c = z - o.z; return a * a + b * b + c * c; }
  public boolean isChunkLoaded() { return false; }
  public org.bukkit.block.Block getBlock() { return blocks.apply(this); }
  public org.bukkit.util.Vector getDirection() { return null; }
  @Override public String toString() { return "Loc(" + x + "," + y + "," + z + ")"; }
}
