package de.oppermann.mcnet.admin.ui;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** MiniMessage-Helfer und Item-Bau. */
public final class Text {

  public static final String PREFIX = "<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> "; // i18n-ignore (Markenname)

  private Text() {
  }

  public static Component mm(String miniMessage) {
    return MiniMessage.miniMessage().deserialize(miniMessage, new TagResolver[0]);
  }

  public static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("<", "\\<");
  }

  /** Item mit Namen und Lore (leere Zeilen fallen weg); Kursivschrift wird abgeschaltet. */
  public static ItemStack item(Material material, String name, String... lore) {
    return named(new ItemStack(material), name, lore);
  }

  public static ItemStack named(ItemStack it, String name, String... lore) {
    ItemMeta meta = it.getItemMeta();
    if (meta != null) {
      meta.displayName(mm("<!i>" + name));
      List<Component> l = new ArrayList<>();
      for (String line : lore) {
        if (line != null && !line.isEmpty()) {
          l.add(mm("<!i><gray>" + line)); // i18n-ignore
        }
      }
      meta.lore(l);
      it.setItemMeta(meta);
    }
    return it;
  }

  public static void ok(org.bukkit.command.CommandSender to, String msg) {
    to.sendRichMessage(PREFIX + "<green>" + msg);
  }

  public static void info(org.bukkit.command.CommandSender to, String msg) {
    to.sendRichMessage(PREFIX + "<gray>" + msg);
  }

  public static void error(org.bukkit.command.CommandSender to, String msg) {
    to.sendRichMessage(PREFIX + "<red>" + msg);
  }
}
