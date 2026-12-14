package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.Json;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Grenzwerte und Discord-Schalter. */
public final class MonitorConfig {
  final Map<AlertKind, Boolean> discord = new ConcurrentHashMap<>();
  public volatile double lagTps = 15;
  volatile int lagMinutes = 3;
  volatile int hangMinutes = 3;
  public volatile int ramPercent = 95;
  volatile int hostRamPercent = 95;
  public volatile int diskPercent = 90;

  MonitorConfig() {
    for (AlertKind k : AlertKind.values()) {
      discord.put(k, true); // wie bisher: alles nach Discord
    }
  }

  public boolean discord(AlertKind k) {
    return discord.getOrDefault(k, true);
  }

  public Map<String, Object> toJson() {
    Map<String, Object> m = new LinkedHashMap<>();
    Map<String, Object> d = new LinkedHashMap<>();
    for (AlertKind k : AlertKind.values()) {
      d.put(k.id, discord(k));
    }
    m.put("discord", d);
    m.put("lagTps", lagTps);
    m.put("lagMinutes", lagMinutes);
    m.put("hangMinutes", hangMinutes);
    m.put("ramPercent", ramPercent);
    m.put("hostRamPercent", hostRamPercent);
    m.put("diskPercent", diskPercent);
    return m;
  }

  /** Übernimmt die bekannten Felder (mit Plausibilitätsgrenzen). */
  void apply(Map<String, Object> m) {
    Map<String, Object> d = Json.obj(m.get("discord"));
    for (AlertKind k : AlertKind.values()) {
      if (d.get(k.id) instanceof Boolean b) {
        discord.put(k, b);
      }
    }
    if (m.get("lagTps") instanceof Number n) {
      lagTps = clamp(n.doubleValue(), 1, 19.5);
    }
    if (m.get("lagMinutes") instanceof Number n) {
      lagMinutes = (int) clamp(n.intValue(), 1, 60);
    }
    if (m.get("hangMinutes") instanceof Number n) {
      hangMinutes = (int) clamp(n.intValue(), 1, 60);
    }
    if (m.get("ramPercent") instanceof Number n) {
      ramPercent = (int) clamp(n.intValue(), 50, 100);
    }
    if (m.get("hostRamPercent") instanceof Number n) {
      hostRamPercent = (int) clamp(n.intValue(), 50, 100);
    }
    if (m.get("diskPercent") instanceof Number n) {
      diskPercent = (int) clamp(n.intValue(), 50, 100);
    }
  }

  private static double clamp(double v, double min, double max) {
    return Math.max(min, Math.min(max, v));
  }
}
