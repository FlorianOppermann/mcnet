package de.oppermann.mcnet.economy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/** Beträge: intern Cent, angezeigt mit Währung (z. B. "12,50 $"). */
public final class Money {

  private final String symbol;
  private final String singular;
  private final String plural;

  public Money(String symbol, String singular, String plural) {
    this.symbol = symbol;
    this.singular = singular;
    this.plural = plural;
  }

  /** "12.5", "12,50", "1000" → Cent; null = keine gültige Zahl (negativ, mehr als 2 Nachkommastellen …). */
  public static Long parse(String s) {
    if (s == null) {
      return null;
    }
    String t = s.strip().replace(',', '.');
    if (!t.matches("\\d{1,13}(\\.\\d{1,2})?")) {
      return null;
    }
    return new BigDecimal(t).movePointRight(2).longValueExact();
  }

  public static double toDouble(long cents) {
    return BigDecimal.valueOf(cents).movePointLeft(2).doubleValue();
  }

  /** Vault-Beträge (double) → Cent, auf ganze Cent gerundet. */
  public static long fromDouble(double amount) {
    return BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValue();
  }

  public String format(long cents, Locale locale) {
    String n = String.format(locale, cents % 100 == 0 ? "%,.0f" : "%,.2f", toDouble(cents));
    return n + " " + symbol;
  }

  public String singular() {
    return singular;
  }

  public String plural() {
    return plural;
  }
}
