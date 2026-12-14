package de.oppermann.mcnet.admin.enchant;

import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Eigene Verzauberung mit eigener Wirkung (Vorbereitung – noch keine eingebaut). Die Stufe liegt in den
 * Item-Daten (siehe {@link CustomEnchants}), die Wirkung hängt an den Ereignissen unten; was eine
 * Verzauberung nicht braucht, lässt sie leer.
 *
 * <p>Neue Verzauberung: Klasse anlegen, in {@link CustomEnchants#BUILTIN} eintragen, Texte
 * {@code customenchant.<id>.name} und {@code .description} in die Sprachdateien.
 */
public interface CustomEnchant {

  /** a-z, 0-9 und _ – Teil des Speicherschlüssels, nie ändern. */
  String id();

  int maxLevel();

  /** Darf auf dieses Item? (Admins können über das Menü trotzdem alles.) */
  default boolean canApply(ItemStack item) {
    return true;
  }

  /** Spieler baut mit dem verzauberten Werkzeug einen Block ab. */
  default void onBlockBreak(BlockBreakEvent e, int level) {
  }

  /** Spieler trifft mit der verzauberten Waffe ein Wesen. */
  default void onHit(EntityDamageByEntityEvent e, int level) {
  }
}
