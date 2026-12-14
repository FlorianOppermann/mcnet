package de.oppermann.mcnet.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import de.oppermann.mcnet.common.I18n;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Sprachwahl, Kontext und Platzhalter. */
class I18nTest {

  @Test
  void translatesInTheLanguageOfTheContext() {
    assertEquals("Server", I18n.trIn("de", "dash.server"));
    assertEquals("Players online", I18n.trIn("en", "dash.spieler_online"));
    assertEquals("Spieler online", I18n.with("de", () -> I18n.tr("dash.spieler_online")));
    assertEquals("Players online", I18n.with("en", () -> I18n.tr("dash.spieler_online")));
  }

  @Test
  void placeholdersAndUnknownKeys() {
    assertEquals("Usage: /x", I18n.trIn("en", "servercommands.benutzung", "usage", "/x"));
    assertEquals("no.such.key", I18n.tr("no.such.key"));
    assertEquals("a {b}", I18n.format("a {b}"));
  }

  @Test
  void normalizesLocales() {
    assertEquals("en", I18n.normalize(Locale.US));
    assertEquals("de", I18n.normalize("de_AT"));
    assertEquals("en", I18n.normalize("en-GB"));
    assertNull(I18n.normalize("xx"), "unbekannte Sprache");
  }

  @Test
  void sharedTextsUseTheNetworkDefault() {
    String before = I18n.defaultLanguage();
    try {
      I18n.setDefault("de");
      assertEquals("Fehler", I18n.with("en", () -> I18n.shared(() -> I18n.tr("common.error"))));
    } finally {
      I18n.setDefault(before);
    }
  }

  @Test
  void executorCarriesTheLanguage() throws Exception {
    ExecutorService ex = I18n.carrying(Executors.newSingleThreadExecutor());
    try {
      String[] seen = new String[1];
      I18n.run("en", () -> ex.execute(() -> seen[0] = I18n.tr("common.error")));
      ex.shutdown();
      ex.awaitTermination(5, TimeUnit.SECONDS);
      assertEquals("Error", seen[0]);
    } finally {
      ex.shutdownNow();
    }
  }
}
