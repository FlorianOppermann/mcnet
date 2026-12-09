package de.oppermann.mcnet;

/** Fehler, dessen Text direkt dem Spieler angezeigt werden kann. */
final class UserException extends RuntimeException {
  UserException(String message) {
    super(message);
  }
}
