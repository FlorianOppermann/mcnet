package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.util.UserException;
import java.util.Locale;

/** Server-Software, die hinter Velocity mit Modern Forwarding funktioniert. */
public enum ServerType {
  PAPER("PAPER", 1, 13),
  PURPUR("PURPUR", 1, 14),
  FABRIC("FABRIC", 1, 16),
  MODPACK("", 1, 13),
  NEOFORGE("NEOFORGE", 1, 20),
  FORGE("FORGE", 1, 13),
  CUSTOM("CUSTOM", 1, 8);

  final String itzgType;
  public final int minMajor;
  public final int minMinor;

  ServerType(String itzgType, int minMajor, int minMinor) {
    this.itzgType = itzgType;
    this.minMajor = minMajor;
    this.minMinor = minMinor;
  }

  /** Kurzbeschreibung in der aktuellen Sprache. */
  public String description() {
    return I18n.tr("servertype." + id());
  }

  /** Server, für die Spieler einen Mod-Client brauchen (Proxy-Mod, Direktadresse). */
  public boolean isModded() {
    return this == MODPACK || this == NEOFORGE || this == FORGE;
  }

  public boolean isPaperLike() {
    return this == PAPER || this == PURPUR;
  }

  public String id() {
    return name().toLowerCase(Locale.ROOT);
  }

  public static ServerType parse(String s) {
    String v = s.toLowerCase(Locale.ROOT);
    // "vanilla" geht hinter einem Proxy nicht sicher – Fabric ohne Gameplay-Mods kommt dem am nächsten
    if (v.equals("vanilla")) {
      return FABRIC;
    }
    for (ServerType t : values()) {
      if (t.id().equals(v)) {
        return t;
      }
    }
    throw new UserException(I18n.tr("servertype.unbekannter_typ_moeglich_paper_purpur", "s", s));
  }
}
