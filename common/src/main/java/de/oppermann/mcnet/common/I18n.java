package de.oppermann.mcnet.common;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Anzeigetexte aus Sprachdateien: {@code lang/<sprache>.properties} im Plugin-Jar (UTF-8). Eine neue
 * Sprache ist nur eine neue Datei mit denselben Schlüsseln.
 *
 * <p>Platzhalter heißen {@code {name}} und werden paarweise übergeben:
 * {@code I18n.tr("server.started", "server", name)}. Die Sprache kommt aus dem Kontext des Auslösers
 * (Spieler, Dashboard-Login), gesetzt mit {@link #with}/{@link #run}; ohne Kontext gilt der
 * Netzwerk-Standard. Fehlt ein Text in einer Sprache, wird der Standard und dann Deutsch genommen.
 */
public final class I18n {

  /** Sprache, in der alle Texte vorhanden sein müssen (Ausgangssprache). */
  public static final String SOURCE = "de";

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)}");
  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
  private static volatile Map<String, Map<String, String>> bundles = load(I18n.class.getClassLoader());
  private static volatile String defaultLang = SOURCE;

  private I18n() {
  }

  // ================================================================ Übersetzen

  /** Text in der aktuellen Sprache; {@code args} = Name, Wert, Name, Wert … */
  public static String tr(String key, Object... args) {
    return trIn(lang(), key, args);
  }

  /** Text in einer bestimmten Sprache. */
  public static String trIn(String lang, String key, Object... args) {
    String template = lookup(lang, key);
    if (template == null) {
      return key;
    }
    return format(template, args);
  }

  /** Gibt es diesen Schlüssel (in der Ausgangssprache)? */
  public static boolean has(String key) {
    return bundles.getOrDefault(SOURCE, Map.of()).containsKey(key);
  }

  private static String lookup(String lang, String key) {
    Map<String, Map<String, String>> b = bundles;
    for (String l : new String[] {lang, defaultLang, SOURCE}) {
      Map<String, String> m = l == null ? null : b.get(l);
      if (m != null && m.containsKey(key)) {
        return m.get(key);
      }
    }
    return null;
  }

  /** Setzt die Platzhalter ein; unbekannte bleiben stehen. */
  public static String format(String template, Object... args) {
    if (args.length == 0 || template.indexOf('{') < 0) {
      return template;
    }
    Map<String, Object> values = new LinkedHashMap<>();
    for (int i = 0; i + 1 < args.length; i += 2) {
      values.put(String.valueOf(args[i]), args[i + 1]);
    }
    Matcher m = PLACEHOLDER.matcher(template);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String name = m.group(1);
      String rep = values.containsKey(name) ? String.valueOf(values.get(name)) : m.group();
      m.appendReplacement(out, Matcher.quoteReplacement(rep));
    }
    m.appendTail(out);
    return out.toString();
  }

  /** Namen der Platzhalter eines Textes (für die Prüfung der Sprachdateien). */
  public static Set<String> placeholders(String template) {
    Set<String> s = new TreeSet<>();
    Matcher m = PLACEHOLDER.matcher(template);
    while (m.find()) {
      s.add(m.group(1));
    }
    return s;
  }

  // ================================================================ Sprache

  /** Sprache des aktuellen Auslösers, sonst Netzwerk-Standard. */
  public static String lang() {
    String l = CURRENT.get();
    return l != null ? l : defaultLang;
  }

  /** Locale der aktuellen Sprache – für Zahlen (1,5 GB / 1.5 GB). */
  public static Locale locale() {
    return Locale.forLanguageTag(lang());
  }

  public static String defaultLanguage() {
    return defaultLang;
  }

  /** Netzwerk-Standard; unbekannte Sprachen werden ignoriert. Liefert die tatsächlich gesetzte Sprache. */
  public static String setDefault(String lang) {
    String l = normalize(lang);
    if (l != null) {
      defaultLang = l;
    }
    return defaultLang;
  }

  /** Vorhandene Sprachen, z. B. [de, en]. */
  public static Set<String> languages() {
    return new TreeSet<>(bundles.keySet());
  }

  /** "en_US", "en-GB", Locale … → "en", wenn es diese Sprache gibt; sonst null. */
  public static String normalize(Object locale) {
    if (locale == null) {
      return null;
    }
    String s = locale instanceof Locale l ? l.getLanguage() : String.valueOf(locale);
    s = s.trim().toLowerCase(Locale.ROOT);
    int cut = s.indexOf('_') >= 0 ? s.indexOf('_') : s.indexOf('-');
    if (cut > 0) {
      s = s.substring(0, cut);
    }
    return bundles.containsKey(s) ? s : null;
  }

  /** Führt {@code task} in einer Sprache aus (null = Standard). */
  public static <T> T with(String lang, Supplier<T> task) {
    String before = CURRENT.get();
    CURRENT.set(lang);
    try {
      return task.get();
    } finally {
      if (before == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(before);
      }
    }
  }

  /**
   * Text für alle (Discord, Ereignisprotokoll, Warnungen): immer in der Netzwerk-Standardsprache,
   * egal wer das Ereignis ausgelöst hat.
   */
  public static String shared(Supplier<String> text) {
    return with(defaultLang, text);
  }

  public static void run(String lang, Runnable task) {
    with(lang, () -> {
      task.run();
      return null;
    });
  }

  /** Nimmt die aktuelle Sprache mit in einen anderen Thread. */
  public static Runnable carry(Runnable task) {
    String lang = CURRENT.get();
    return () -> run(lang, task);
  }

  /** Executor, dessen Aufgaben die Sprache des Aufrufers behalten. */
  public static ExecutorService carrying(ExecutorService delegate) {
    return new AbstractExecutorService() {
      @Override
      public void execute(Runnable command) {
        delegate.execute(carry(command));
      }

      @Override
      public void shutdown() {
        delegate.shutdown();
      }

      @Override
      public List<Runnable> shutdownNow() {
        return delegate.shutdownNow();
      }

      @Override
      public boolean isShutdown() {
        return delegate.isShutdown();
      }

      @Override
      public boolean isTerminated() {
        return delegate.isTerminated();
      }

      @Override
      public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return delegate.awaitTermination(timeout, unit);
      }
    };
  }

  /** Alle Texte einer Sprache mit diesem Präfix (Dashboard lädt so seine Texte). */
  public static Map<String, String> all(String lang, String prefix) {
    Map<String, String> out = new TreeMap<>();
    Map<String, Map<String, String>> b = bundles;
    for (String l : new String[] {SOURCE, defaultLang, lang}) {
      Map<String, String> m = l == null ? null : b.get(l);
      if (m != null) {
        m.forEach((k, v) -> {
          if (k.startsWith(prefix)) {
            out.put(k, v);
          }
        });
      }
    }
    return out;
  }

  /** Rohdaten einer Sprachdatei (für Tests). */
  public static Map<String, String> bundle(String lang) {
    return bundles.getOrDefault(lang, Map.of());
  }

  // ================================================================ Laden

  /** Lädt alle lang/*.properties neben dieser Klasse (Jar oder Ordner). */
  static Map<String, Map<String, String>> load(ClassLoader cl) {
    Map<String, Map<String, String>> out = new TreeMap<>();
    try {
      Enumeration<URL> roots = cl.getResources("lang");
      Set<String> names = new TreeSet<>();
      while (roots.hasMoreElements()) {
        names.addAll(list(roots.nextElement()));
      }
      if (names.isEmpty()) {
        // manche Classloader liefern keine Ordner – dann die bekannten Namen probieren
        for (String n : new String[] {"de", "en"}) {
          if (cl.getResource("lang/" + n + ".properties") != null) {
            names.add(n);
          }
        }
      }
      for (String n : names) {
        Map<String, String> m = new TreeMap<>();
        Enumeration<URL> files = cl.getResources("lang/" + n + ".properties");
        while (files.hasMoreElements()) {
          try (InputStream in = files.nextElement().openStream();
              Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            Properties p = new Properties();
            p.load(r);
            p.forEach((k, v) -> m.putIfAbsent(String.valueOf(k), String.valueOf(v)));
          }
        }
        out.put(n, m);
      }
    } catch (IOException e) {
      // ohne Sprachdateien liefert tr() die Schlüssel
    }
    return out;
  }

  private static Set<String> list(URL dir) throws IOException {
    Set<String> names = new TreeSet<>();
    if ("file".equals(dir.getProtocol())) {
      try (DirectoryStream<Path> ds = Files.newDirectoryStream(Path.of(dir.toURI()), "*.properties")) {
        for (Path p : ds) {
          String f = p.getFileName().toString();
          names.add(f.substring(0, f.length() - ".properties".length()));
        }
      } catch (URISyntaxException e) {
        throw new IOException(e);
      }
    } else if ("jar".equals(dir.getProtocol())) {
      URLConnection c = dir.openConnection();
      c.setUseCaches(false);
      if (c instanceof JarURLConnection jc) {
        try (JarFile jar = jc.getJarFile()) {
          Enumeration<JarEntry> en = jar.entries();
          while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (n.startsWith("lang/") && n.endsWith(".properties") && n.indexOf('/', 5) < 0) {
              names.add(n.substring(5, n.length() - ".properties".length()));
            }
          }
        }
      }
    }
    return names;
  }

  /** Lädt die Sprachdateien neu (Tests, die eigene Dateien auf den Klassenpfad legen). */
  public static void reload(ClassLoader cl) {
    bundles = load(cl);
  }
}
