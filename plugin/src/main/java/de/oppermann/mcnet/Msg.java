package de.oppermann.mcnet;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Nachrichten im MiniMessage-Format (werden mit sendRichMessage verschickt). */
final class Msg {

  static final String PREFIX = "<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> ";

  private Msg() {
  }

  static String ok(String m) {
    return PREFIX + "<green>" + m + "</green>";
  }

  static String info(String m) {
    return PREFIX + "<gray>" + m + "</gray>";
  }

  static String error(String m) {
    return PREFIX + "<red>" + m + "</red>";
  }

  /** Text aus Fremdquellen (Logs, Fehlermeldungen) für MiniMessage entschärfen. */
  static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("<", "\\<");
  }

  static Throwable unwrap(Throwable t) {
    while ((t instanceof CompletionException || t instanceof ExecutionException)
        && t.getCause() != null) {
      t = t.getCause();
    }
    return t;
  }

  /** Lesbare Fehlermeldung (bereits escaped). */
  static String describe(Throwable t) {
    Throwable c = unwrap(t);
    if (c instanceof UserException || c instanceof DockerClient.DockerException) {
      return esc(c.getMessage());
    }
    return esc(c.getClass().getSimpleName() + ": " + c.getMessage());
  }

  static boolean isExpected(Throwable t) {
    Throwable c = unwrap(t);
    return c instanceof UserException;
  }
}
