package de.oppermann.mcnet.admin;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.Plugin;

/** Spielerköpfe: von einem Spielernamen oder aus einer Textur (Base64-Wert, Textur-Link oder -Hash). */
public final class Heads {

  private static final Pattern NAME = Pattern.compile("\\.?[A-Za-z0-9_]{2,16}");
  private static final Pattern HASH = Pattern.compile("[0-9a-f]{40,80}");
  private static final String TEXTURE_URL = "http://textures.minecraft.net/texture/";

  private Heads() {
  }

  public static boolean isName(String s) {
    return s != null && NAME.matcher(s).matches();
  }

  /** Kopf eines Spielers; das Profil (Skin) wird im Hintergrund von Mojang geholt. */
  public static void ofPlayer(Plugin plugin, String name, Consumer<ItemStack> done) {
    PlayerProfile profile = Bukkit.createProfile(name);
    Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
      try {
        profile.complete(true);
      } catch (RuntimeException ignored) {
        // ohne Skin: Steve-Kopf mit Namen
      }
      Bukkit.getScheduler().runTask(plugin, () -> done.accept(withProfile(profile)));
    });
  }

  /**
   * Kopf aus einer Textur: Base64-Wert (z. B. von minecraft-heads.com, "Value"), ein Link auf
   * textures.minecraft.net oder nur der Hash daraus. null = nicht erkannt.
   */
  public static ItemStack ofTexture(String input) {
    String value = textureValue(input);
    if (value == null) {
      return null;
    }
    PlayerProfile profile = Bukkit.createProfile(UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)), null);
    profile.setProperty(new ProfileProperty("textures", value));
    return withProfile(profile);
  }

  /** Eingabe → Base64-Wert der "textures"-Eigenschaft (null = unbekanntes Format). */
  static String textureValue(String input) {
    if (input == null) {
      return null;
    }
    String s = input.strip();
    String url = null;
    if (s.startsWith("http://textures.minecraft.net/texture/") || s.startsWith("https://textures.minecraft.net/texture/")) {
      url = TEXTURE_URL + s.substring(s.lastIndexOf('/') + 1);
    } else if (HASH.matcher(s).matches()) {
      url = TEXTURE_URL + s;
    }
    if (url != null) {
      String json = "{\"textures\":{\"SKIN\":{\"url\":\"" + url + "\"}}}";
      return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
    try {
      String decoded = new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
      return decoded.contains("textures") ? s : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static ItemStack withProfile(PlayerProfile profile) {
    ItemStack head = new ItemStack(Material.PLAYER_HEAD);
    if (head.getItemMeta() instanceof SkullMeta meta) {
      meta.setPlayerProfile(profile);
      head.setItemMeta(meta);
    }
    return head;
  }
}
