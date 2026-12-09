package org.bukkit.entity;
import org.bukkit.inventory.*;
public interface HumanEntity extends LivingEntity {
  PlayerInventory getInventory(); InventoryView openInventory(Inventory inventory); default void closeInventory() { throw new UnsupportedOperationException(); }
  org.bukkit.GameMode getGameMode(); void setGameMode(org.bukkit.GameMode mode); void setSaturation(float value); void setFoodLevel(int value);
}
