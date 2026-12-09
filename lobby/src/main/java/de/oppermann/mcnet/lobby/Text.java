package de.oppermann.mcnet.lobby;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** MiniMessage-Helfer und Item-Bau. */
final class Text {

  static final String PREFIX = "<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> ";

  private Text() {
  }

  static Component mm(String miniMessage) {
    return MiniMessage.miniMessage().deserialize(miniMessage, new TagResolver[0]);
  }

  static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("<", "\\<");
  }

  /** Item mit Namen und Lore; Kursivschrift wird abgeschaltet. */
  static ItemStack item(Material material, String name, String... lore) {
    ItemStack it = new ItemStack(material);
    ItemMeta meta = it.getItemMeta();
    if (meta != null) {
      meta.displayName(mm("<!i>" + name));
      List<Component> l = new ArrayList<>();
      for (String line : lore) {
        l.add(mm("<!i><gray>" + line));
      }
      meta.lore(l);
      it.setItemMeta(meta);
    }
    return it;
  }
}
