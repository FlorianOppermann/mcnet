package de.oppermann.mcnet.lobby.ui;

import de.oppermann.mcnet.common.I18n;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * Sprache je Spieler in der Lobby. Velocity schickt mit jeder Antwort die Sprache des Spielers mit
 * (eigene Wahl per /lang, sonst Client-Sprache, sonst Netzwerk-Standard); bis dahin gilt die
 * Client-Sprache.
 */
public final class Lang {

  private static final Map<UUID, String> FROM_PROXY = new ConcurrentHashMap<>();

  private Lang() {
  }

  /** Sprache dieses Spielers. */
  public static String of(Player p) {
    String l = FROM_PROXY.get(p.getUniqueId());
    if (l != null) {
      return l;
    }
    String client = I18n.normalize(p.locale());
    return client != null ? client : I18n.defaultLanguage();
  }

  /** Für Ereignisse mit beliebiger Entity: Spieler bekommen ihre Sprache, sonst Standard. */
  public static String of(Entity e) {
    return e instanceof Player p ? of(p) : I18n.defaultLanguage();
  }

  /** Merkt sich, was Velocity meldet ("lang" und "langDefault" aus einer Antwort). */
  public static void fromProxy(Player p, Object lang, Object networkDefault) {
    if (networkDefault != null) {
      I18n.setDefault(String.valueOf(networkDefault));
    }
    String l = I18n.normalize(lang);
    if (l != null) {
      FROM_PROXY.put(p.getUniqueId(), l);
    }
  }

  public static void forget(UUID player) {
    FROM_PROXY.remove(player);
  }

  public static void run(Entity e, Runnable task) {
    I18n.run(of(e), task);
  }

  public static <T> T with(Player p, Supplier<T> task) {
    return I18n.with(of(p), task);
  }
}
