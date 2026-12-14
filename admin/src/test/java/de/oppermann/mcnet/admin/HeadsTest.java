package de.oppermann.mcnet.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.admin.enchant.CustomEnchants;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

/** Texturen für eigene Köpfe und römische Stufen. */
class HeadsTest {

  private static String decode(String b64) {
    return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
  }

  @Test
  void acceptsLinksHashesAndValues() {
    String hash = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
    assertTrue(decode(Heads.textureValue(hash)).contains("http://textures.minecraft.net/texture/" + hash));
    assertTrue(decode(Heads.textureValue("https://textures.minecraft.net/texture/" + hash)).contains(hash));
    String value = Base64.getEncoder().encodeToString("{\"textures\":{}}".getBytes(StandardCharsets.UTF_8));
    assertEquals(value, Heads.textureValue(value));
    assertNull(Heads.textureValue("hallo welt"), "kein Format");
    assertTrue(Heads.isName("Notch") && Heads.isName(".BedrockSteve"));
    assertTrue(!Heads.isName("https://x"), "Link ist kein Name");
  }

  @Test
  void romanLevels() {
    assertEquals("IV", CustomEnchants.roman(4));
    assertEquals("XLII", CustomEnchants.roman(42));
    assertEquals("CCLV", CustomEnchants.roman(255));
  }
}
