package de.oppermann.mcnet.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.LangCheck;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sprachdateien des Proxys: vollständig, gleiche Platzhalter, keine unbekannten Schlüssel im Code. */
class LanguageFilesTest {

  private static final Path LANG = Path.of("src/main/resources/lang");
  private final Map<String, Map<String, String>> langs = LangCheck.load(LANG);

  @Test
  void everyLanguageHasEveryKeyWithTheSamePlaceholders() {
    assertTrue(langs.size() >= 2, "mindestens de und en: " + langs.keySet());
    List<String> problems = LangCheck.consistency(langs, I18n.SOURCE);
    assertEquals(List.of(), problems, problems.size() + " Probleme in " + LANG);
  }

  @Test
  void javaUsesOnlyExistingKeys() {
    List<String> unknown = LangCheck.unknownKeys(Path.of("src/main/java"), ".java", LangCheck.JAVA,
        langs.get(I18n.SOURCE));
    assertEquals(List.of(), unknown, "Schlüssel fehlen in de.properties");
  }

  @Test
  void webPagesUseOnlyExistingKeys() {
    Map<String, String> de = langs.get(I18n.SOURCE);
    for (String suffix : List.of(".js", ".html")) {
      List<String> unknown = LangCheck.unknownKeys(Path.of("src/main/resources"), suffix, LangCheck.WEB, de);
      assertEquals(List.of(), unknown, "Schlüssel fehlen in de.properties (" + suffix + ")");
    }
  }

  @Test
  void webKeysAreInTheirOwnArea() {
    // Dashboard bekommt nur dash.*, die öffentlichen Seiten nur pub.* ausgeliefert
    LangCheck.usedKeys(Path.of("src/main/resources/web"), ".js", LangCheck.WEB).keySet()
        .forEach(k -> assertTrue(k.startsWith("dash."), "Dashboard nutzt " + k));
    for (String dir : List.of("map", "stats")) {
      LangCheck.usedKeys(Path.of("src/main/resources", dir), "", LangCheck.WEB).keySet()
          .forEach(k -> assertTrue(k.startsWith("pub."), dir + " nutzt " + k));
    }
  }

  @Test
  void loadedBundlesMatchTheFiles() {
    assertEquals(langs.keySet(), I18n.languages());
    assertEquals("Server", I18n.trIn("de", "dash.server"));
  }
}
