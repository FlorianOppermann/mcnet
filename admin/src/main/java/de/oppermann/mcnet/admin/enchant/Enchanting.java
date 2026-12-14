package de.oppermann.mcnet.admin.enchant;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/**
 * Vanilla-Verzauberungen frei vergeben: jede Verzauberung auf jedes Item, Stufe bis 255 (über dem normalen
 * Maximum). Auf Büchern landen sie als gespeicherte Verzauberung, damit man sie per Amboss weitergeben kann.
 */
public final class Enchanting {

  /** Höchste Stufe, die Minecraft speichert. */
  public static final int MAX_LEVEL = 255;

  private Enchanting() {
  }

  /** Alle Verzauberungen des Servers (auch die aus Datapacks), nach Namen sortiert. */
  public static List<Enchantment> all() {
    List<Enchantment> l = new ArrayList<>();
    RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).iterator().forEachRemaining(l::add);
    l.sort(Comparator.comparing(e -> e.getKey().toString()));
    return l;
  }

  public static Enchantment byKey(String key) {
    String k = key == null ? "" : key.toLowerCase(java.util.Locale.ROOT);
    if (!k.contains(":")) {
      k = "minecraft:" + k;
    }
    for (Enchantment e : all()) {
      if (e.getKey().toString().equals(k)) {
        return e;
      }
    }
    return null;
  }

  /** MiniMessage-Text für den Namen (der Client übersetzt ihn selbst). */
  public static String nameTag(Enchantment e) {
    return "<lang:enchantment." + e.getKey().getNamespace() + "." + e.getKey().getKey() + ">";
  }

  public static Map<Enchantment, Integer> levels(ItemStack item) {
    if (item.getItemMeta() instanceof EnchantmentStorageMeta book) {
      return book.getStoredEnchants();
    }
    return item.getEnchantments();
  }

  /** Verzaubern ohne Einschränkung (falsches Item, über Maximum, sich ausschließende Verzauberungen). */
  public static void apply(ItemStack item, Enchantment e, int level) {
    int l = Math.max(1, Math.min(MAX_LEVEL, level));
    if (item.getItemMeta() instanceof EnchantmentStorageMeta book) {
      book.addStoredEnchant(e, l, true);
      item.setItemMeta(book);
    } else {
      item.addUnsafeEnchantment(e, l);
    }
  }

  public static void remove(ItemStack item, Enchantment e) {
    if (item.getItemMeta() instanceof EnchantmentStorageMeta book) {
      book.removeStoredEnchant(e);
      item.setItemMeta(book);
    } else {
      item.removeEnchantment(e);
    }
  }
}
