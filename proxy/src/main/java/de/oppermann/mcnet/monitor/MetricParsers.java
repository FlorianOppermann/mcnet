package de.oppermann.mcnet.monitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;

/**
 * Liest die Antworten der RCON-Befehle (tick query, tps/mspt, list, chunkinfo …) und die Host-Messung (/proc) in
 * Zahlen.
 */
final class MetricParsers {

  private MetricParsers() {
  }

  static String clean(String s) {
    return s == null ? "" : s.replaceAll("§.", "").replaceAll("\u001b\\[[0-9;]*[A-Za-z]", "");
  }

  public static boolean unknown(String out) {
    String s = clean(out).toLowerCase(Locale.ROOT);
    return s.contains("unknown or incomplete command") || s.contains("unknown command")
        || s.contains("incorrect argument for command");
  }

  static double num(String s) {
    return Double.parseDouble(s.replace(',', '.'));
  }

  public static double players(String out) {
    Matcher m = PerformanceMonitor.LIST.matcher(clean(out));
    return m.find() ? Integer.parseInt(m.group(1)) : Double.NaN;
  }

  /** /tick query → {Ziel-TPS, Ø ms, P50, P95}; NaN wo nichts steht; null wenn eingefroren/Sprint. */
  public static double[] tickQuery(String out) {
    String s = clean(out);
    String lower = s.toLowerCase(Locale.ROOT);
    if (lower.contains("frozen") || lower.contains("sprinting")) {
      return null; // kein normaler Betrieb – keine Lag-Aussage möglich
    }
    double[] r = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
    Matcher m = PerformanceMonitor.TICK_RATE.matcher(s);
    if (m.find()) {
      r[0] = num(m.group(1));
    }
    m = PerformanceMonitor.TICK_AVG.matcher(s);
    if (m.find()) {
      r[1] = num(m.group(1));
    }
    m = PerformanceMonitor.TICK_PCT.matcher(s);
    if (m.find()) {
      r[2] = num(m.group(1));
      r[3] = num(m.group(2));
    }
    return r;
  }

  /** Paper /mspt: "avg/min/max" für 5s, 10s, 1m → Ø und Max der letzten Minute. */
  public static double[] paperMspt(String out) {
    Matcher m = PerformanceMonitor.MSPT.matcher(clean(out));
    double[] last = null;
    while (m.find()) {
      last = new double[] {num(m.group(1)), num(m.group(3))};
    }
    return last;
  }

  public static double count(String out) {
    String s = clean(out);
    Matcher m = PerformanceMonitor.COUNT.matcher(s);
    if (m.find()) {
      return Integer.parseInt(m.group(1));
    }
    return s.contains("Test failed") ? 0 : Double.NaN;
  }

  /** /paper chunkinfo *: bei mehreren Welten ist die Summe die größte "Total"-Zahl. */
  public static double chunks(String out) {
    Matcher m = PerformanceMonitor.CHUNKS.matcher(clean(out));
    double max = Double.NaN;
    while (m.find()) {
      double v = Integer.parseInt(m.group(1));
      max = Double.isNaN(max) ? v : Math.max(max, v);
    }
    return max;
  }

  /** Erste "cpu"-Zeile aus /proc/stat → {belegt, gesamt} in Ticks. */
  public static long[] cpuTicks(String line) {
    String[] p = line.trim().split("\\s+");
    if (p.length < 5 || !p[0].equals("cpu")) {
      return null;
    }
    long total = 0;
    long idle = 0;
    for (int i = 1; i < p.length && i <= 8; i++) {
      long v = Long.parseLong(p[i]);
      total += v;
      if (i == 4 || i == 5) {
        idle += v; // idle + iowait
      }
    }
    return new long[] {total - idle, total};
  }

  public static double cpuPercent(long[] before, long[] after) {
    if (before == null || after == null || after[1] <= before[1]) {
      return Double.NaN;
    }
    return 100.0 * (after[0] - before[0]) / (after[1] - before[1]);
  }

  /** Ausgabe des Mess-Jobs auf einem Knoten ohne Proxmox → {CPU %, RAM belegt, RAM gesamt}. */
  public static double[] parseHostJob(String out) {
    List<long[]> cpu = new ArrayList<>();
    double total = Double.NaN;
    double avail = Double.NaN;
    for (String line : out.split("\n")) {
      String l = line.trim();
      if (l.startsWith("cpu ")) {
        cpu.add(cpuTicks(l));
      } else if (l.startsWith("MemTotal:")) {
        total = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024.0;
      } else if (l.startsWith("MemAvailable:")) {
        avail = Long.parseLong(l.replaceAll("[^0-9]", "")) / 1024.0;
      }
    }
    double pct = cpu.size() >= 2 ? cpuPercent(cpu.get(0), cpu.get(cpu.size() - 1)) : Double.NaN;
    return new double[] {pct, total - avail, total};
  }
}
