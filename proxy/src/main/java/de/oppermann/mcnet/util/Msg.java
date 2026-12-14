package de.oppermann.mcnet.util;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.docker.DockerClient;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/** Nachrichten im MiniMessage-Format (werden mit sendRichMessage verschickt). */
public final class Msg {

  public static final String PREFIX = "<dark_gray>[<aqua>mcnet</aqua>]</dark_gray> "; // i18n-ignore: Markenname

  private Msg() {
  }

  public static String ok(String m) {
    return PREFIX + "<green>" + m + "</green>";
  }

  public static String info(String m) {
    return PREFIX + "<gray>" + m + "</gray>";
  }

  public static String error(String m) {
    return PREFIX + "<red>" + m + "</red>";
  }

  /** Text aus Fremdquellen (Logs, Fehlermeldungen) für MiniMessage entschärfen. */
  public static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("<", "\\<");
  }

  public static Throwable unwrap(Throwable t) {
    while ((t instanceof CompletionException || t instanceof ExecutionException)
        && t.getCause() != null) {
      t = t.getCause();
    }
    return t;
  }

  /** Lesbare Fehlermeldung (bereits escaped). */
  public static String describe(Throwable t) {
    Throwable c = unwrap(t);
    if (c instanceof UserException || c instanceof DockerClient.DockerException) {
      return esc(c.getMessage());
    }
    return esc(c.getClass().getSimpleName() + ": " + c.getMessage());
  }

  public static boolean isExpected(Throwable t) {
    Throwable c = unwrap(t);
    return c instanceof UserException;
  }
}
