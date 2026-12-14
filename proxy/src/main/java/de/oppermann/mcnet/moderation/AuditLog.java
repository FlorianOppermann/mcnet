package de.oppermann.mcnet.moderation;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;

/**
 * Protokoll: wer hat wann was im Netzwerk geändert – aus dem Spiel, dem Lobby-Menü,
 * dem Dashboard oder Discord. Eine JSON-Zeile pro Eintrag in audit.log, ältere als
 * die Aufbewahrungszeit (Standard 90 Tage) werden regelmäßig entfernt.
 */
public final class AuditLog {

  public static final String GAME = "Spiel";
  public static final String MENU = "Lobby-Menü"; // i18n-ignore: wird so ins Protokoll gespeichert
  public static final String WEB = "Dashboard";
  public static final String DISCORD = "Discord";
  public static final String CONSOLE = "Konsole";
  public static final String SYSTEM = "System";

  public record Entry(long t, String who, String via, String action, String target, String detail) {
    public Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("t", t);
      m.put("who", who);
      m.put("via", via);
      m.put("action", action);
      if (target != null) {
        m.put("target", target);
      }
      if (detail != null) {
        m.put("detail", detail);
      }
      return m;
    }

    boolean matches(String q) {
      return contains(who, q) || contains(action, q) || contains(target, q) || contains(detail, q)
          || contains(via, q);
    }

    private static boolean contains(String s, String q) {
      return s != null && s.toLowerCase(Locale.ROOT).contains(q);
    }
  }

  private static final int MAX_ENTRIES = 100_000;
  private static final long TRIM_EVERY_MS = 6 * 3_600_000L;

  private final Path file;
  private final Logger log;
  private final long retentionMs;
  private final Deque<Entry> entries = new ArrayDeque<>();
  private long lastTrim;
  private long lastT;

  public AuditLog(Path file, Logger log, int retentionDays) {
    this.file = file;
    this.log = log;
    this.retentionMs = retentionDays * 86_400_000L;
    load();
  }

  private void load() {
    if (file == null || !Files.exists(file)) {
      return;
    }
    long limit = System.currentTimeMillis() - retentionMs;
    boolean dropped = false;
    try {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        if (line.isBlank()) {
          continue;
        }
        try {
          Map<String, Object> m = Json.obj(Json.parse(line));
          long t = m.get("t") instanceof Number n ? n.longValue() : 0;
          if (t < limit) {
            dropped = true;
            continue;
          }
          entries.addLast(new Entry(t, Json.str(m, "who"), Json.str(m, "via"), Json.str(m, "action"),
              Json.str(m, "target"), Json.str(m, "detail")));
          lastT = Math.max(lastT, t);
        } catch (RuntimeException bad) {
          dropped = true; // kaputte Zeile (z. B. Absturz beim Schreiben) überspringen
        }
      }
      while (entries.size() > MAX_ENTRIES) {
        entries.removeFirst();
        dropped = true;
      }
    } catch (IOException e) {
      log.error("audit.log konnte nicht gelesen werden", e);
    }
    lastTrim = System.currentTimeMillis();
    if (dropped) {
      rewrite();
    }
  }

  /** Neuer Eintrag. Lange Texte werden gekürzt, Zeilenumbrüche entfernt. */
  public synchronized Entry record(String who, String via, String action, String target, String detail) {
    long t = Math.max(System.currentTimeMillis(), lastT + 1); // eindeutig & sortiert (für "weitere laden")
    lastT = t;
    Entry e = new Entry(t, clip(who, 40), clip(via, 20), clip(action, 40), clip(target, 80), clip(detail, 300));
    entries.addLast(e);
    while (entries.size() > MAX_ENTRIES) {
      entries.removeFirst();
    }
    if (file != null) {
      try {
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.write(e.toJson()) + "\n", StandardCharsets.UTF_8,
            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      } catch (IOException ex) {
        log.warn("audit.log nicht schreibbar: " + ex.getMessage());
      }
    }
    if (t - lastTrim > TRIM_EVERY_MS) {
      trim(t);
    }
    return e;
  }

  private static String clip(String s, int max) {
    if (s == null) {
      return null;
    }
    String t = s.replaceAll("[\\r\\n\\t]+", " ").strip();
    if (t.isEmpty()) {
      return null;
    }
    return t.length() > max ? t.substring(0, max - 1) + "…" : t;
  }

  /** Alte Einträge entfernen und die Datei neu schreiben. */
  synchronized void trim(long now) {
    lastTrim = now;
    long limit = now - retentionMs;
    boolean dropped = false;
    for (Iterator<Entry> it = entries.iterator(); it.hasNext(); ) {
      if (it.next().t() < limit) {
        it.remove();
        dropped = true;
      } else {
        break; // sortiert
      }
    }
    if (dropped) {
      rewrite();
    }
  }

  private void rewrite() {
    if (file == null) {
      return;
    }
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      StringBuilder b = new StringBuilder();
      for (Entry e : entries) {
        b.append(Json.write(e.toJson())).append('\n');
      }
      Files.writeString(tmp, b.toString(), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      log.warn("audit.log konnte nicht aufgeräumt werden: " + e.getMessage());
    }
  }

  /**
   * Suche, neueste zuerst. q: Freitext (leer = alles), via: Quelle (leer = alle),
   * before: nur Einträge vor diesem Zeitpunkt (0 = ab jetzt).
   */
  public synchronized List<Entry> query(String q, String via, long before, int limit) {
    String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
    List<Entry> out = new ArrayList<>();
    for (Iterator<Entry> it = entries.descendingIterator(); it.hasNext() && out.size() < limit; ) {
      Entry e = it.next();
      if (before > 0 && e.t() >= before) {
        continue;
      }
      if (via != null && !via.isBlank() && !via.equalsIgnoreCase(e.via())) {
        continue;
      }
      if (!needle.isEmpty() && !e.matches(needle)) {
        continue;
      }
      out.add(e);
    }
    return out;
  }

  public synchronized int size() {
    return entries.size();
  }
}
