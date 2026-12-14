package de.oppermann.mcnet.admin.enchant;

import de.oppermann.mcnet.common.I18n;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Eigene Verzauberungen: Ablage auf dem Item (Item-Daten "mcnet:custom_enchants" = "id:stufe,…") und
 * Weiterleitung der Ereignisse an die Wirkung. Die Liste ist noch leer – das Gerüst steht, damit neue
 * Verzauberungen nur noch ihre Wirkung brauchen.
 */
public final class CustomEnchants implements Listener {

  /** Eingebaute eigene Verzauberungen (noch keine). */
  static final List<CustomEnchant> BUILTIN = List.of();

  private static final String LORE_MARK = "​"; // markiert unsere Lore-Zeilen

  private final NamespacedKey key;
  private final Map<String, CustomEnchant> all = new LinkedHashMap<>();

  public CustomEnchants(Plugin plugin) {
    this.key = new NamespacedKey(plugin, "custom_enchants");
    BUILTIN.forEach(this::register);
  }

  public void register(CustomEnchant e) {
    all.put(e.id(), e);
  }

  public List<CustomEnchant> all() {
    return new ArrayList<>(all.values());
  }

  public CustomEnchant get(String id) {
    return all.get(id);
  }

  /** Stufen der eigenen Verzauberungen auf dem Item. */
  public Map<String, Integer> levels(ItemStack item) {
    Map<String, Integer> out = new LinkedHashMap<>();
    ItemMeta meta = item == null ? null : item.getItemMeta();
    if (meta == null) {
      return out;
    }
    String raw = meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
    if (raw == null || raw.isEmpty()) {
      return out;
    }
    for (String part : raw.split(",")) {
      String[] kv = part.split(":");
      if (kv.length == 2) {
        try {
          out.put(kv[0], Integer.parseInt(kv[1]));
        } catch (NumberFormatException ignored) {
          // kaputter Eintrag: überspringen
        }
      }
    }
    return out;
  }

  /** Setzen (level &lt;= 0 entfernt) und die Lore-Zeilen neu schreiben. */
  public void set(ItemStack item, CustomEnchant e, int level) {
    Map<String, Integer> l = levels(item);
    if (level <= 0) {
      l.remove(e.id());
    } else {
      l.put(e.id(), level);
    }
    ItemMeta meta = item.getItemMeta();
    if (meta == null) {
      return;
    }
    StringBuilder sb = new StringBuilder();
    l.forEach((id, lv) -> sb.append(sb.isEmpty() ? "" : ",").append(id).append(':').append(lv));
    if (sb.isEmpty()) {
      meta.getPersistentDataContainer().remove(key);
    } else {
      meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, sb.toString());
    }
    List<Component> lore = new ArrayList<>();
    for (Map.Entry<String, Integer> en : l.entrySet()) {
      lore.add(Component.text(LORE_MARK + I18n.trIn(I18n.defaultLanguage(), "customenchant." + en.getKey() + ".name")
          + " " + roman(en.getValue()), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
    }
    List<Component> old = meta.lore();
    if (old != null) {
      for (Component c : old) {
        if (!net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c)
            .startsWith(LORE_MARK)) {
          lore.add(c);
        }
      }
    }
    meta.lore(lore);
    item.setItemMeta(meta);
  }

  public static String roman(int n) {
    if (n <= 0 || n > 3999) {
      return String.valueOf(n);
    }
    String[] r = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
    int[] v = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < v.length; i++) {
      while (n >= v[i]) {
        sb.append(r[i]);
        n -= v[i];
      }
    }
    return sb.toString();
  }

  // ---------------------------------------------------------------- Wirkung

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onBreak(BlockBreakEvent e) {
    if (all.isEmpty()) {
      return;
    }
    levels(e.getPlayer().getInventory().getItemInMainHand()).forEach((id, lv) -> {
      CustomEnchant ce = all.get(id);
      if (ce != null) {
        ce.onBlockBreak(e, lv);
      }
    });
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onHit(EntityDamageByEntityEvent e) {
    if (all.isEmpty() || !(e.getDamager() instanceof Player p)) {
      return;
    }
    levels(p.getInventory().getItemInMainHand()).forEach((id, lv) -> {
      CustomEnchant ce = all.get(id);
      if (ce != null) {
        ce.onHit(e, lv);
      }
    });
  }
}
