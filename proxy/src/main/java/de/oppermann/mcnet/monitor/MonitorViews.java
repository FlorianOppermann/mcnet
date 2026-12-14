package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.util.UserException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Messwerte fürs Dashboard aufbereiten: Übersicht mit Sparklines, Zeitreihen je Bereich. */
public final class MonitorViews {

  private final PerformanceMonitor monitor;

  MonitorViews(PerformanceMonitor monitor) {
    this.monitor = monitor;
  }

  static List<Object> rows(Iterable<double[]> rows) {
    List<Object> out = new ArrayList<>();
    for (double[] r : rows) {
      out.add(row(r));
    }
    return out;
  }

  /** Zeile für JSON: Zeit ganzzahlig, Werte auf eine Nachkommastelle, NaN → null. */
  public static List<Object> row(double[] r) {
    List<Object> l = new ArrayList<>(r.length);
    l.add((long) r[0]);
    for (int i = 1; i < r.length; i++) {
      l.add(Double.isNaN(r[i]) ? null : Math.round(r[i] * 10) / 10.0);
    }
    return l;
  }

  static String fmt(double v) {
    return String.format(Locale.GERMANY, "%.1f", v);
  }

  static String gb(double mb) {
    return String.format(Locale.GERMANY, "%.1f GB", mb / 1024);
  }

  private Map<String, Object> current(MetricSeries s, List<String> fields, int sparkIndex) {
    Map<String, Object> m = new LinkedHashMap<>();
    if (s == null) {
      return m;
    }
    double[] last = s.last();
    if (last != null && monitor.now() - last[0] <= 180) {
      List<Object> r = row(last);
      for (int i = 0; i < fields.size(); i++) {
        m.put(fields.get(i), r.get(i + 1));
      }
      m.put("t", r.get(0));
    }
    List<Object> spark = new ArrayList<>();
    for (double[] r : s.tail(60)) {
      spark.add(Double.isNaN(r[sparkIndex]) ? null : Math.round(r[sparkIndex] * 10) / 10.0);
    }
    m.put("spark", spark);
    return m;
  }

  /** Übersicht für die Leistungs-Seite. */
  public Map<String, Object> overview() {
    List<Object> srv = new ArrayList<>();
    for (ManagedServer s : monitor.mgr.all()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", s.name);
      m.put("status", monitor.mgr.isPending(s.name) ? "starting" : s.running ? "running" : "sleeping");
      m.put("node", s.node);
      m.put("type", s.type.id());
      m.put("ram", s.ram);
      m.put("now", current(monitor.series.get(PerformanceMonitor.serverKey(s.name)), PerformanceMonitor.SERVER_FIELDS, 1));
      srv.add(m);
    }
    List<Object> hs = new ArrayList<>();
    for (NodeRegistry.Node n : monitor.mgr.nodes().all()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", n.name);
      m.put("label", PerformanceMonitor.label(n));
      m.put("online", n.local() || (n.online && !n.poweredOff));
      m.put("now", current(monitor.series.get(PerformanceMonitor.nodeKey(n.name)), PerformanceMonitor.HOST_FIELDS, 1));
      hs.add(m);
    }
    List<Object> act = new ArrayList<>();
    for (Alert a : monitor.alerts.activeAlerts()) {
      act.add(a.toJson());
    }
    List<Object> rec = new ArrayList<>();
    for (Alert a : monitor.alerts.history(30)) {
      rec.add(a.toJson());
    }
    List<Object> kinds = new ArrayList<>();
    for (AlertKind k : AlertKind.values()) {
      kinds.add(Map.of("id", k.id, "label", k.label()));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("servers", srv);
    out.put("hosts", hs);
    out.put("active", act);
    out.put("recent", rec);
    out.put("config", monitor.config.toJson());
    out.put("kinds", kinds);
    out.put("now", monitor.now());
    return out;
  }

  static long rangeSeconds(String r) {
    return switch (r == null ? "6h" : r) {
      case "1h" -> 3600;
      case "24h" -> 24 * 3600;
      case "7d" -> 7 * 24 * 3600;
      default -> 6 * 3600;
    };
  }

  /** Zeitreihe für ein Diagramm. */
  public Map<String, Object> seriesJson(String kind, String name, String range) {
    boolean node = "node".equals(kind);
    if (name == null || (node ? monitor.mgr.nodes().get(name) == null : monitor.mgr.get(name) == null)) {
      throw new UserException(node ? I18n.tr("monitorviews.knoten_gibt_es_nicht") : I18n.tr("monitorviews.server_gibt_es_nicht"));
    }
    long r = rangeSeconds(range);
    MetricSeries s = monitor.series.get(node ? PerformanceMonitor.nodeKey(name) : PerformanceMonitor.serverKey(name));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("fields", node ? PerformanceMonitor.HOST_FIELDS : PerformanceMonitor.SERVER_FIELDS);
    out.put("from", monitor.now() - r);
    out.put("to", monitor.now());
    out.put("step", r > PerformanceMonitor.FINE_KEEP ? PerformanceMonitor.COARSE_STEP : 60);
    out.put("rows", s == null ? List.of() : rows(s.query(r, monitor.now())));
    out.put("config", monitor.config.toJson());
    if (!node) {
      ManagedServer ms = monitor.mgr.get(name);
      out.put("ramLimit", MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(ms.ram)) / 1048576);
    }
    return out;
  }
}
