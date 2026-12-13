package de.oppermann.mcnet.util;

/** Fehler, dessen Text direkt dem Spieler angezeigt werden kann. */
public final class UserException extends RuntimeException {
  public UserException(String message) {
    super(message);
  }
}
