package de.oppermann.mcnet.i18n;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.state.NetworkState;
import java.util.Collection;
import java.util.function.Supplier;

/**
 * Welche Sprache für wen gilt: gewählte Sprache des Spielers (/lang), sonst die Sprache seines
 * Minecraft-Clients, sonst der Netzwerk-Standard. Konsole, Discord und Hintergrundaufgaben nutzen
 * den Netzwerk-Standard.
 */
public final class Languages {

  private static volatile NetworkState state;
  private static volatile String fallback = I18n.SOURCE;

  private Languages() {
  }

  /** Beim Start: Netzwerk-Standard aus dem gespeicherten Zustand oder aus MCNET_LANGUAGE. */
  public static void init(NetworkState s, String envDefault) {
    state = s;
    String env = I18n.normalize(envDefault);
    fallback = env != null ? env : I18n.SOURCE;
    String saved = s == null ? null : s.language();
    I18n.setDefault(saved != null ? saved : fallback);
  }

  /** Netzwerk-Standard ändern (null = zurück auf MCNET_LANGUAGE). Liefert die gültige Sprache. */
  public static String setNetworkDefault(String lang) {
    String l = lang == null ? null : I18n.normalize(lang);
    NetworkState s = state;
    if (s != null) {
      s.setLanguage(l);
    }
    return I18n.setDefault(l != null ? l : fallback);
  }

  /** Spieler: seine Sprache; Dashboard/Konsole: die Sprache des laufenden Vorgangs (sonst Standard). */
  public static String of(CommandSource src) {
    return src instanceof Player p ? of(p) : I18n.lang();
  }

  public static String of(Player p) {
    NetworkState s = state;
    String chosen = s == null ? null : I18n.normalize(s.playerLanguage(p.getUniqueId()));
    if (chosen != null) {
      return chosen;
    }
    String client = I18n.normalize(p.getEffectiveLocale());
    return client != null ? client : I18n.defaultLanguage();
  }

  /** Mit /lang gewählt? (sonst automatisch) */
  public static String chosen(Player p) {
    NetworkState s = state;
    return s == null ? null : s.playerLanguage(p.getUniqueId());
  }

  public static void choose(Player p, String lang) {
    NetworkState s = state;
    if (s != null) {
      s.setPlayerLanguage(p.getUniqueId(), lang);
    }
  }

  /** Führt {@code task} in der Sprache dieses Absenders aus. */
  public static void run(CommandSource src, Runnable task) {
    I18n.run(of(src), task);
  }

  /** Dieselbe Nachricht an viele Spieler – jeweils in ihrer Sprache erzeugt. */
  public static void broadcast(Collection<? extends Player> players, Supplier<String> text) {
    for (Player p : players) {
      I18n.run(of(p), () -> p.sendRichMessage(text.get()));
    }
  }
}
