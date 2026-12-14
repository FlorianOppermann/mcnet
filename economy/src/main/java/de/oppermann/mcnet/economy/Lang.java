package de.oppermann.mcnet.economy;

import de.oppermann.mcnet.common.I18n;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Sprache je Spieler: die seines Minecraft-Clients, sonst Deutsch. */
public final class Lang {

  private Lang() {
  }

  public static String of(CommandSender s) {
    if (s instanceof Player p) {
      String l = I18n.normalize(p.locale());
      if (l != null) {
        return l;
      }
    }
    return I18n.defaultLanguage();
  }

  public static void run(CommandSender s, Runnable task) {
    I18n.run(of(s), task);
  }
}
