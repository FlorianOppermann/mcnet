package org.bukkit.inventory;
public class ItemStack {
  private final org.bukkit.Material type;
  public ItemStack(org.bukkit.Material type) { this.type = type; }
  public org.bukkit.Material getType() { return type; }
  public org.bukkit.inventory.meta.ItemMeta getItemMeta() { return null; }
  public boolean setItemMeta(org.bukkit.inventory.meta.ItemMeta itemMeta) { return false; }
}
