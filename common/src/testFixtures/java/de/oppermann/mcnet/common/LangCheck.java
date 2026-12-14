package de.oppermann.mcnet.common;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Prüft die Sprachdateien eines Moduls (für die Tests von Proxy und Lobby): Jede Sprache hat genau die
 * Schlüssel der Ausgangssprache mit denselben Platzhaltern, und jeder im Code benutzte Schlüssel existiert.
 */
public final class LangCheck {

  /** Schlüssel in Java: I18n.tr("key"…), I18n.trIn(lang, "key"…), I18n.tr(x ? "a" : "b"…). */
  public static final List<Pattern> JAVA = List.of(
      Pattern.compile("I18n\\.tr\\(\\s*\"([a-z0-9_]+(?:\\.[a-z0-9_]+)+)\""),
      Pattern.compile("I18n\\.trIn\\([^,()]+,\\s*\"([a-z0-9_]+(?:\\.[a-z0-9_]+)+)\""),
      Pattern.compile("I18n\\.tr\\(\\s*[^\"()]*\\?\\s*\"([a-z0-9_]+(?:\\.[a-z0-9_]+)+)\"\\s*:\\s*\"([a-z0-9_]+(?:\\.[a-z0-9_]+)+)\""));
  /** Schlüssel im Dashboard/auf den öffentlichen Seiten: t('key'…) bzw. data-i18n…="key". */
  public static final List<Pattern> WEB = List.of(
      Pattern.compile("\\btx\\(\\s*'([a-z0-9_]+(?:\\.[a-z0-9_]+)+)'"),
      Pattern.compile("data-i18n(?:-[a-z-]+)?=\"([a-z0-9_]+(?:\\.[a-z0-9_]+)+)\""));

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)}");

  private LangCheck() {
  }

  /** Alle {@code <sprache>.properties} eines Ordners (UTF-8). */
  public static Map<String, Map<String, String>> load(Path langDir) {
    Map<String, Map<String, String>> out = new TreeMap<>();
    try (Stream<Path> files = Files.list(langDir)) {
      for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".properties")).toList()) {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
          p.load(r);
        }
        Map<String, String> m = new TreeMap<>();
        p.forEach((k, v) -> m.put(String.valueOf(k), String.valueOf(v)));
        out.put(f.getFileName().toString().replace(".properties", ""), m);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out;
  }

  /** Fehlende/überzählige Schlüssel und abweichende Platzhalter gegenüber der Ausgangssprache. */
  public static List<String> consistency(Map<String, Map<String, String>> langs, String source) {
    List<String> problems = new ArrayList<>();
    Map<String, String> src = langs.get(source);
    if (src == null) {
      return List.of("Ausgangssprache " + source + ".properties fehlt");
    }
    for (Map.Entry<String, Map<String, String>> e : langs.entrySet()) {
      String lang = e.getKey();
      Map<String, String> m = e.getValue();
      for (String k : src.keySet()) {
        if (!m.containsKey(k)) {
          problems.add(lang + ": fehlt " + k);
        } else if (!placeholders(src.get(k)).equals(placeholders(m.get(k)))) {
          problems.add(lang + ": " + k + " hat Platzhalter " + placeholders(m.get(k)) + ", erwartet "
              + placeholders(src.get(k)));
        } else if (m.get(k).isBlank() && !src.get(k).isBlank()) {
          problems.add(lang + ": " + k + " ist leer");
        }
      }
      for (String k : m.keySet()) {
        if (!src.containsKey(k)) {
          problems.add(lang + ": " + k + " gibt es in " + source + " nicht");
        }
      }
    }
    return problems;
  }

  /** Im Code benutzte Schlüssel, die es in der Ausgangssprache nicht gibt. */
  public static List<String> unknownKeys(Path root, String fileSuffix, List<Pattern> patterns,
      Map<String, String> source) {
    List<String> problems = new ArrayList<>();
    for (Map.Entry<String, Set<String>> e : usedKeys(root, fileSuffix, patterns).entrySet()) {
      if (!source.containsKey(e.getKey())) {
        problems.add(e.getKey() + " (benutzt in " + String.join(", ", e.getValue()) + ")");
      }
    }
    return problems;
  }

  /** Schlüssel → Dateien, in denen er vorkommt. */
  public static Map<String, Set<String>> usedKeys(Path root, String fileSuffix, List<Pattern> patterns) {
    Map<String, Set<String>> out = new TreeMap<>();
    try (Stream<Path> files = Files.walk(root)) {
      for (Path f : files.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(fileSuffix)).toList()) {
        String text = Files.readString(f, StandardCharsets.UTF_8);
        for (Pattern p : patterns) {
          Matcher m = p.matcher(text);
          while (m.find()) {
            for (int g = 1; g <= m.groupCount(); g++) {
              if (m.group(g) != null) {
                out.computeIfAbsent(m.group(g), k -> new TreeSet<>()).add(f.getFileName().toString());
              }
            }
          }
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out;
  }

  public static Set<String> placeholders(String template) {
    Set<String> s = new TreeSet<>();
    Matcher m = PLACEHOLDER.matcher(template);
    while (m.find()) {
      s.add(m.group(1));
    }
    return s;
  }
}
