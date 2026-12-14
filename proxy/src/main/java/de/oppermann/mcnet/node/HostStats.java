package de.oppermann.mcnet.node;

import de.oppermann.mcnet.common.I18n;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Speicher des Hosts. Ohne lxcfs zeigt /proc/meminfo im Container die Werte des
 * ganzen Servers – genau das, was wir für die Prüfung vor dem Start brauchen.
 */
public final class HostStats {

  public record Mem(int totalMb, int availableMb) {
  }

  public static Path meminfo = Path.of("/proc/meminfo");

  private HostStats() {
  }

  /** null, wenn nicht lesbar (dann wird nicht geprüft). */
  public static Mem memory() {
    try {
      long total = -1;
      long avail = -1;
      for (String line : Files.readAllLines(meminfo)) {
        if (line.startsWith("MemTotal:")) {
          total = kb(line);
        } else if (line.startsWith("MemAvailable:")) {
          avail = kb(line);
        }
      }
      return total > 0 && avail >= 0 ? new Mem((int) (total / 1024), (int) (avail / 1024)) : null;
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  private static long kb(String line) {
    return Long.parseLong(line.replaceAll("[^0-9]", ""));
  }

  public static String gb(int mb) {
    return String.format(I18n.locale(), "%.1f GB", mb / 1024.0);
  }
}
