package de.oppermann.mcnet.util;

/** Fehler, dessen Text direkt dem Spieler angezeigt werden kann. */
public final class UserException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public UserException(String message) {
    super(message);
  }
}
