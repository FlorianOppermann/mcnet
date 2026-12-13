package de.oppermann.mcnet.server;

import de.oppermann.mcnet.util.UserException;
import java.util.Locale;

/** Server-Software, die hinter Velocity mit Modern Forwarding funktioniert. */
public enum ServerType {
  PAPER("PAPER", "Paper – Plugins, gute Performance", 1, 13),
  PURPUR("PURPUR", "Purpur – Paper mit mehr Einstellungen", 1, 14),
  FABRIC("FABRIC", "Fabric – Mods (fabric-api + FabricProxy-Lite automatisch)", 1, 16),
  MODPACK("", "Modpack von CurseForge/Modrinth – pack=…, loader=…, Version nötig", 1, 13),
  NEOFORGE("NEOFORGE", "NeoForge mit eigenen Mods / übernommener Server (Version nötig)", 1, 20),
  FORGE("FORGE", "Forge mit eigenen Mods / übernommener Server (Version nötig)", 1, 13),
  CUSTOM("CUSTOM", "Eigene Server-Jar – im Dashboard hochladen oder jar=https://…", 1, 8);

  final String itzgType;
  public final String description;
  public final int minMajor;
  public final int minMinor;

  ServerType(String itzgType, String description, int minMajor, int minMinor) {
    this.itzgType = itzgType;
    this.description = description;
    this.minMajor = minMajor;
    this.minMinor = minMinor;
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
    throw new UserException("Unbekannter Typ '" + s + "'. Möglich: paper, purpur, fabric, vanilla, modpack, neoforge, forge, custom");
  }
}
