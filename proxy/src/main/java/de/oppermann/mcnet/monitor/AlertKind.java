package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.I18n;

public enum AlertKind {
  LAG("lag"),
  CRASH("crash"),
  RAM("ram"),
  DISK("disk");

  public final String id;

  AlertKind(String id) {
    this.id = id;
  }

  /** Anzeigename in der aktuellen Sprache. */
  public String label() {
    return I18n.tr("alertkind." + id);
  }

  static AlertKind of(String id) {
    for (AlertKind k : values()) {
      if (k.id.equals(id)) {
        return k;
      }
    }
    return null;
  }
}
