package de.oppermann.mcnet.stats;

import java.util.Map;

/** unit: n = Anzahl, time = Sekunden, cm = Strecke. */
public record Metric(String id, String label, String unit) {
  Map<String, Object> json() {
    return Map.of("id", id, "label", label, "unit", unit);
  }
}
