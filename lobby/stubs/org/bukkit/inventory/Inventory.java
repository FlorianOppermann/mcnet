package org.bukkit.inventory;
public interface Inventory { int getSize(); void setItem(int index, ItemStack item); InventoryHolder getHolder(); void clear(); }
