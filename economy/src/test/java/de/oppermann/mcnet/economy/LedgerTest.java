package de.oppermann.mcnet.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Kontostände, Überweisungen, Speichern und Beträge. */
class LedgerTest {

  @Test
  void transfersAndPersists() throws Exception {
    Path dir = Files.createTempDirectory("eco");
    Ledger l = new Ledger(dir.resolve("balances.json"));
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    l.open(a, "Alex", 10_000);
    l.open(b, "Bea", 0);
    assertTrue(l.transfer(a, b, "Bea", 2_550));
    assertEquals(7_450L, l.balance(a));
    assertEquals(2_550L, l.balance(b));
    assertTrue(!l.transfer(b, a, "Alex", 999_999), "nicht genug Geld");
    assertTrue(!l.add(b, "Bea", -3_000), "kein Minus");
    assertEquals("Alex", l.top(1).get(0).name());
    l.save();
    Ledger again = new Ledger(dir.resolve("balances.json"));
    again.load();
    assertEquals(2_550L, again.balance(again.byName("bea").id()));
    l.open(a, "Alex", 10_000);
    assertEquals(7_450L, l.balance(a), "zweites Öffnen gibt kein Startgeld");
  }

  @Test
  void parsesAndFormatsAmounts() {
    assertEquals(1250L, Money.parse("12,50"));
    assertEquals(1250L, Money.parse("12.5"));
    assertEquals(100_000L, Money.parse("1000"));
    assertEquals(null, Money.parse("-5"));
    assertEquals(null, Money.parse("1.234"));
    assertEquals(null, Money.parse("abc"));
    assertEquals(1235L, Money.fromDouble(12.345));
    Money m = new Money("$", "Dollar", "Dollar");
    assertEquals("1.000 $", m.format(100_000, Locale.GERMANY));
    assertEquals("12,50 $", m.format(1250, Locale.GERMANY));
    assertEquals("1,000 $", m.format(100_000, Locale.US));
  }
}
