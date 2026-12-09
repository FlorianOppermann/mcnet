package org.bukkit.inventory.meta;
public interface ItemMeta {
  default void displayName(net.kyori.adventure.text.Component displayName) { throw new UnsupportedOperationException(); }
  void lore(java.util.List<? extends net.kyori.adventure.text.Component> lore);
}
