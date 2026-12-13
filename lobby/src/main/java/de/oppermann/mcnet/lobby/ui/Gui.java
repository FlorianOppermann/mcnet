package de.oppermann.mcnet.lobby.ui;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Ein Kisten-Menü: jedes Feld kann eine Aktion haben. Alle Klicks werden abgefangen. */
public final class Gui implements InventoryHolder {

  interface Action {
    void run(Player p);
  }

  private final Inventory inventory;
  private final Map<Integer, Action> actions = new HashMap<>();
  private final Map<Integer, Action> shiftActions = new HashMap<>();

  Gui(int rows, String title) {
    this.inventory = Bukkit.createInventory(this, rows * 9, Text.mm(title));
  }

  Gui set(int slot, ItemStack item, Action action) {
    inventory.setItem(slot, item);
    if (action != null) {
      actions.put(slot, action);
    }
    return this;
  }

  Gui shift(int slot, Action action) {
    shiftActions.put(slot, action);
    return this;
  }

  public void click(Player p, int rawSlot, boolean shift) {
    Action a = shift && shiftActions.containsKey(rawSlot) ? shiftActions.get(rawSlot) : actions.get(rawSlot);
    if (a != null) {
      a.run(p);
    }
  }

  public int size() {
    return inventory.getSize();
  }

  void open(Player p) {
    p.openInventory(inventory);
  }

  @Override
  public Inventory getInventory() {
    return inventory;
  }
}
