package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.Json;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minutenwerte (24 h) und 10-Minuten-Mittel (7 Tage); NaN = kein Wert. */
public final class MetricSeries {
  final int width;
  final ArrayDeque<double[]> fine = new ArrayDeque<>();
  final ArrayDeque<double[]> coarse = new ArrayDeque<>();
  private long bucket = Long.MIN_VALUE;
  private double[] sum;
  private int[] count;
  volatile boolean dirty;

  public MetricSeries(int fields) {
    this.width = fields + 1;
  }

  public synchronized void add(double[] row) {
    long t = (long) row[0];
    fine.addLast(row);
    long b = Math.floorDiv(t, PerformanceMonitor.COARSE_STEP) * PerformanceMonitor.COARSE_STEP;
    if (b != bucket) {
      flush();
      bucket = b;
      sum = new double[width];
      count = new int[width];
    }
    for (int i = 1; i < width; i++) {
      if (!Double.isNaN(row[i])) {
        sum[i] += row[i];
        count[i]++;
      }
    }
    prune(t);
    dirty = true;
  }

  private void flush() {
    double[] avg = partial();
    if (avg != null) {
      coarse.addLast(avg);
    }
  }

  /** Mittel des angefangenen 10-Minuten-Blocks oder null. */
  private double[] partial() {
    if (sum == null) {
      return null;
    }
    double[] avg = new double[width];
    avg[0] = bucket;
    boolean any = false;
    for (int i = 1; i < width; i++) {
      avg[i] = count[i] == 0 ? Double.NaN : sum[i] / count[i];
      any |= count[i] > 0;
    }
    return any ? avg : null;
  }

  private void prune(long now) {
    while (!fine.isEmpty() && fine.peekFirst()[0] < now - PerformanceMonitor.FINE_KEEP) {
      fine.removeFirst();
    }
    while (!coarse.isEmpty() && coarse.peekFirst()[0] < now - PerformanceMonitor.COARSE_KEEP) {
      coarse.removeFirst();
    }
  }

  /** Zeilen der letzten range Sekunden: bis 24 h minutengenau, darüber 10-Minuten-Mittel. */
  public synchronized List<double[]> query(long range, long now) {
    List<double[]> out = new ArrayList<>();
    long from = now - range;
    if (range <= PerformanceMonitor.FINE_KEEP) {
      for (double[] r : fine) {
        if (r[0] >= from) {
          out.add(r);
        }
      }
      return out;
    }
    for (double[] r : coarse) {
      if (r[0] >= from) {
        out.add(r);
      }
    }
    double[] p = partial();
    if (p != null) {
      out.add(p);
    }
    return out;
  }

  public synchronized double[] last() {
    return fine.peekLast();
  }

  synchronized List<double[]> tail(int n) {
    List<double[]> all = new ArrayList<>(fine);
    return all.subList(Math.max(0, all.size() - n), all.size());
  }

  public synchronized String toJson() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("fine", MonitorViews.rows(fine));
    m.put("coarse", MonitorViews.rows(coarse));
    return Json.write(m);
  }

  public synchronized void load(String json, long now) {
    Map<String, Object> m = Json.obj(Json.parse(json));
    read(Json.arr(m.get("fine")), fine);
    read(Json.arr(m.get("coarse")), coarse);
    prune(now);
  }

  private void read(List<Object> src, Deque<double[]> dst) {
    for (Object o : src) {
      List<Object> l = Json.arr(o);
      if (l.size() != width) {
        continue; // anderes Format (neue Spalten) – alten Wert verwerfen
      }
      double[] r = new double[width];
      for (int i = 0; i < width; i++) {
        r[i] = l.get(i) instanceof Number n ? n.doubleValue() : Double.NaN;
      }
      dst.addLast(r);
    }
  }
}
