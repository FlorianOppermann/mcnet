package de.oppermann.mcnet.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.LangCheck;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sprachdateien des Economy-Plugins: vollständig, gleiche Platzhalter, alle Schlüssel vorhanden. */
class LanguageFilesTest {

  private final Map<String, Map<String, String>> langs = LangCheck.load(Path.of("src/main/resources/lang"));

  @Test
  void everyLanguageHasEveryKeyWithTheSamePlaceholders() {
    assertTrue(langs.size() >= 2, "mindestens de und en: " + langs.keySet());
    List<String> problems = LangCheck.consistency(langs, I18n.SOURCE);
    assertEquals(List.of(), problems, problems.size() + " Probleme");
  }

  @Test
  void javaUsesOnlyExistingKeys() {
    Map<String, String> de = langs.get(I18n.SOURCE);
    assertEquals(List.of(), LangCheck.unknownKeys(Path.of("src/main/java"), ".java", LangCheck.JAVA, de));
  }
}
