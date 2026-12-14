package de.oppermann.mcnet.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerType;
import java.io.InputStream;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Mitgelieferte Server-Plugins (admin, economy) als Pakete. */
class BundledPluginsTest {

  @Test
  void onlyPaperFrom121() throws Exception {
    assertTrue(PluginPacks.atLeast121("1.21.4") && PluginPacks.atLeast121("26.3") && PluginPacks.atLeast121("latest")
        && PluginPacks.atLeast121(null));
    assertTrue(!PluginPacks.atLeast121("1.20.4") && !PluginPacks.atLeast121("1.16.5"));
    assertNull(PluginPacks.bundled("admin", List.of("fabric"), "1.21.4"), "nicht für Fabric");
    assertNull(PluginPacks.bundled("admin", List.of("paper", "spigot", "bukkit"), "1.20.4"), "nicht vor 1.21");
    assertNull(PluginPacks.bundled("gibtsnicht", List.of("paper"), "1.21.4"), "unbekanntes Plugin");
  }

  @Test
  void packsListBundledPluginsForPaperOnly() {
    ManagedServer paper = new ManagedServer("x", ServerType.PAPER, "26.3", "2G", "F", 1);
    ManagedServer fabric = new ManagedServer("y", ServerType.FABRIC, "26.3", "2G", "F", 1);
    assertEquals(List.of("mcnet:economy", "vaultunlocked"), PluginPacks.itemsFor(PluginPacks.builtin("economy"), paper));
    assertTrue(PluginPacks.itemsFor(PluginPacks.builtin("admin"), fabric).isEmpty(), "admin gibt es nur für Paper");
  }

  @Test
  void bundledJarsAreInTheBuild() throws Exception {
    // im Gradle-Build liegen die Jars unter bundled/ – lokal ohne Gradle fehlen sie, dann nur der Rest
    try (InputStream in = PluginPacks.bundledJar("mcnet-admin")) {
      if (in == null) {
        return;
      }
    }
    PluginPacks.Resolved r = PluginPacks.bundled("admin", List.of("paper", "spigot", "bukkit"), "1.21.4");
    assertTrue(r != null && r.file().startsWith("mcnet-admin-") && r.file().endsWith(".jar") && r.sha1().length() == 40,
        "aufgelöst: " + r);
    assertTrue(PluginPacks.bundled("economy", List.of("paper"), "26.3") != null, "economy mitgeliefert");
  }
}
