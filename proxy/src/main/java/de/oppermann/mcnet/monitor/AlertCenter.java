package de.oppermann.mcnet.monitor;

import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Warnungen: auslösen, beenden, Verlauf führen und – je nach Einstellung – nach Discord schicken. */
public final class AlertCenter {

  private final PerformanceMonitor monitor;

  private final Map<String, Alert> active = new ConcurrentHashMap<>();

  final Deque<Alert> history = new ArrayDeque<>();

  AlertCenter(PerformanceMonitor monitor) {
    this.monitor = monitor;
  }

  synchronized void saveAlerts() throws IOException {
    if (monitor.dir == null) {
      return;
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("config", monitor.config.toJson());
    List<Object> h = new ArrayList<>();
    for (Alert a : history) {
      h.add(a.toJson());
    }
    m.put("history", h);
    PerformanceMonitor.write(monitor.dir.resolve("alerts.json"), Json.write(m));
  }

  private static String key(AlertKind k, String subject) {
    return k.id + ":" + subject;
  }

  /** Warnung setzen (nur beim ersten Mal melden). */
  public void raise(AlertKind k, String subject, String text, String logs) {
    synchronized (this) {
      Alert a = active.get(key(k, subject));
      if (a != null) {
        active.put(key(k, subject), new Alert(k, subject, text, a.since(), 0)); // Text aktualisieren
        return;
      }
      active.put(key(k, subject), new Alert(k, subject, text, monitor.now(), 0));
    }
    monitor.log.warn("Warnung: " + text.replace("**", ""));
    if (monitor.config.discord(k)) {
      send(text, logs);
    }
  }

  /** Warnung aufheben; okText null = still. */
  void resolve(AlertKind k, String subject, String okText) {
    Alert a;
    synchronized (this) {
      a = active.remove(key(k, subject));
      if (a == null) {
        return;
      }
      remember(new Alert(k, subject, a.text(), a.since(), monitor.now()));
    }
    if (okText != null && monitor.config.discord(k)) {
      send(okText, null);
    }
  }

  /** Einmaliges Ereignis (z. B. Absturz): kommt in den Verlauf und – je nach Einstellung – nach Discord. */
  public void event(AlertKind k, String subject, String text, String logs) {
    synchronized (this) {
      Alert hang = active.remove(key(k, subject));
      long t = monitor.now();
      remember(new Alert(k, subject, hang != null ? hang.text() : text, hang != null ? hang.since() : t, t));
      if (hang != null) {
        remember(new Alert(k, subject, text, t, t));
      }
    }
    if (monitor.config.discord(k)) {
      send(text, logs);
    }
  }

  private void remember(Alert a) {
    history.addFirst(a);
    while (history.size() > 100) {
      history.removeLast();
    }
    try {
      saveAlerts();
    } catch (IOException e) {
      monitor.log.debug("alerts.json: " + e.getMessage());
    }
  }

  private void send(String text, String logs) {
    try {
      monitor.discord.accept(text, logs);
    } catch (RuntimeException e) {
      // Discord darf die Überwachung nie stören
    }
  }

  public synchronized List<Alert> activeAlerts() {
    List<Alert> l = new ArrayList<>(active.values());
    l.sort((a, b) -> Long.compare(b.since(), a.since()));
    return l;
  }

  public synchronized List<Alert> history(int n) {
    return new ArrayList<>(history).subList(0, Math.min(n, history.size()));
  }
}
