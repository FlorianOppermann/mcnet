package de.oppermann.mcnet.monitor;

import java.util.LinkedHashMap;
import java.util.Map;

/** Eine Warnung; ended = 0 solange sie aktiv ist. */
public record Alert(AlertKind kind, String subject, String text, long since, long ended) {
  Map<String, Object> toJson() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("kind", kind.id);
    m.put("label", kind.label());
    m.put("subject", subject);
    m.put("text", text);
    m.put("since", since);
    if (ended > 0) {
      m.put("ended", ended);
    }
    return m;
  }
}
