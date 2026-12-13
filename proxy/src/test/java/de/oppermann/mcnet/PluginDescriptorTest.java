package de.oppermann.mcnet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import de.oppermann.mcnet.common.Json;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** velocity-plugin.json wird beim Bauen aus @Plugin erzeugt – Velocity lädt das Plugin nur damit. */
class PluginDescriptorTest {

  @Test
  void descriptorIsGeneratedFromAnnotation() throws Exception {
    try (InputStream in = McNetPlugin.class.getResourceAsStream("/velocity-plugin.json")) {
      assertNotNull(in, "velocity-plugin.json fehlt (Annotation-Processor von velocity-api nicht aktiv?)");
      Map<String, Object> d = Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
      assertEquals("mcnet", d.get("id"));
      assertEquals(McNetPlugin.class.getName(), d.get("main"));
      assertEquals(BuildConstants.VERSION, d.get("version"));
    }
  }
}
