package org.bukkit.event.entity;
public class EntityDamageEvent extends org.bukkit.event.Event {
  public org.bukkit.entity.Entity getEntity() { throw new UnsupportedOperationException(); }
  public DamageCause getCause() { throw new UnsupportedOperationException(); }
  public void setCancelled(boolean cancel) { throw new UnsupportedOperationException(); }
  public enum DamageCause { VOID }
}
