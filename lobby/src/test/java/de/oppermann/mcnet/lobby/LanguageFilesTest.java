package de.oppermann.mcnet.lobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.LangCheck;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sprachdateien der Lobby: vollständig, gleiche Platzhalter, keine unbekannten Schlüssel im Code. */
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
}
