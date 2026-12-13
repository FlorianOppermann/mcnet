package de.oppermann.mcnet.server;

import de.oppermann.mcnet.util.UserException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Hilfsfunktionen rund um Minecraft-Versionen, Java-Images und RAM-Angaben. */
public final class MinecraftVersions {

  private static final Pattern VERSION = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?$");
  private static final Pattern RAM = Pattern.compile("^(\\d+)([mMgG])$");

  private MinecraftVersions() {
  }

  /** "latest" → "LATEST"; sonst unverändert. Wirft bei ungültigen Zeichen. */
  public static String normalize(String v) {
    if (v == null || v.isBlank() || v.equalsIgnoreCase("latest")) {
      return "LATEST";
    }
    if (!v.matches("[0-9A-Za-z.\\-]{1,32}")) {
      throw new UserException("Ungültige Version: " + v);
    }
    int[] p = parse(v);
    if (p != null && p[0] == 1 && p[1] >= 22) {
      // Seit 2026 zählt Minecraft nach Jahr: 26.1, 26.2, 26.3 … – "1.26.3" gibt es nicht
      String hint = p[1] >= 26 ? p[1] + "." + Math.max(1, p[2]) : "26.3";
      throw new UserException("Version " + v + " gibt es nicht. Meintest du " + hint
          + "? (Seit 2026 ohne \"1.\" davor, oder einfach latest)");
    }
    if (p != null && p[0] >= 2 && p[0] <= 25) {
      throw new UserException("Version " + v + " gibt es nicht. Beispiele: 26.3, 1.21.4, latest");
    }
    return v;
  }

  /**
   * Zerlegt eine Version in {major, minor, patch}. LATEST zählt als neueste Version.
   * Unbekannte Formate (Snapshots wie 24w14a) → null.
   */
  static int[] parse(String v) {
    if ("LATEST".equals(v)) {
      return new int[] {999, 0, 0};
    }
    Matcher m = VERSION.matcher(v);
    if (!m.matches()) {
      return null;
    }
    return new int[] {
        Integer.parseInt(m.group(1)),
        Integer.parseInt(m.group(2)),
        m.group(3) == null ? 0 : Integer.parseInt(m.group(3))};
  }

  /** true, wenn v >= major.minor (z. B. atLeast(v, 1, 19)). Unbekannte Formate gelten als neu. */
  public static boolean atLeast(String v, int major, int minor) {
    int[] p = parse(v);
    if (p == null) {
      return true;
    }
    return p[0] > major || (p[0] == major && p[1] >= minor);
  }

  /** Passender Tag von itzg/minecraft-server für die Minecraft-Version. */
  public static String javaTag(String v) {
    int[] p = parse(v);
    if (p == null || p[0] == 999) {
      return "latest";
    }
    if (p[0] >= 26) {
      return "java25"; // neues Versionsschema (26.x) braucht Java 25
    }
    if (p[0] != 1) {
      return "latest";
    }
    int minor = p[1];
    int patch = p[2];
    if (minor <= 12) {
      return "java8";
    }
    if (minor <= 15) {
      return "java11";
    }
    if (minor == 16) {
      return "java16";
    }
    if (minor <= 19 || (minor == 20 && patch <= 4)) {
      return "java17";
    }
    return "java21"; // 1.20.5 – 1.21.x
  }

  public static int parseRamMb(String ram) {
    Matcher m = RAM.matcher(ram.trim());
    if (!m.matches()) {
      throw new UserException("RAM-Angabe ungültig: " + ram + " (Beispiele: 2G, 1536M)");
    }
    int n = Integer.parseInt(m.group(1));
    return m.group(2).toLowerCase(Locale.ROOT).equals("g") ? n * 1024 : n;
  }

  /** Container-Limit = Heap + JVM-Overhead (mind. 512 MB oder 25 %). */
  /** Start-Heap bei dynamischem Heap: ein Viertel, mindestens 512 MB, höchstens 2 GB. */
  public static int initHeapMb(int heapMb) {
    return Math.min(heapMb, Math.max(512, Math.min(2048, heapMb / 4)));
  }

  /**
   * RAM, mit dem das Budget für einen startenden Server rechnet, wenn der Heap dynamisch ist:
   * die Hälfte des Container-Limits, mindestens Start-Heap + 512 MB. Laufende Server zählen mit
   * ihrem echten Verbrauch; Wachstum fängt die Reserve (und ggf. zram) ab.
   */
  public static int startNeedMb(int heapMb) {
    int limit = (int) (containerLimitBytes(heapMb) / 1048576);
    return Math.min(limit, Math.max(initHeapMb(heapMb) + 512, limit / 2));
  }

  public static long containerLimitBytes(int heapMb) {
    long overhead = Math.max(512, heapMb / 4);
    return (heapMb + overhead) * 1024L * 1024L;
  }
}
