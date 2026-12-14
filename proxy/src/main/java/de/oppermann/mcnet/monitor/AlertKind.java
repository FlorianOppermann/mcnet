package de.oppermann.mcnet.monitor;

public enum AlertKind {
  LAG("lag", "Lag"),
  CRASH("crash", "Absturz / hängt"),
  RAM("ram", "RAM fast voll"),
  DISK("disk", "Platte fast voll");

  public final String id;
  public final String label;

  AlertKind(String id, String label) {
    this.id = id;
    this.label = label;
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
