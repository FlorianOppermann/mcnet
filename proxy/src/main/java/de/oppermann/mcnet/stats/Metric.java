package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.common.I18n;
import java.util.Map;

/** Ein Wert der Spielerstatistik. unit: n = Anzahl, time = Sekunden, cm = Strecke. Name aus metric.&lt;id&gt;. */
public record Metric(String id, String unit) {
  public String label() {
    return I18n.tr("metric." + id);
  }

  Map<String, Object> json() {
    return Map.of("id", id, "label", label(), "unit", unit);
  }
}
