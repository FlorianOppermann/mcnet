package de.oppermann.mcnet.map;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Farben für die Live-Karte: eine Farbe pro Block (ungefährer Mittelwert der Textur von oben),
 * Biom-Tönung für Gras, Laub und Wasser. Blöcke aus Mods bekommen eine Farbe nach ihrem Namen
 * (…_log → Holz, …_leaves → Laub, …_ore → Stein …).
 */
public final class BlockColors {

  static final int INVISIBLE = 1;
  static final int WATER = 2;
  public static final int TINT_GRASS = 4;
  public static final int TINT_FOLIAGE = 8;

  /** Farbe (0xRRGGBB) und Eigenschaften eines Blocks. */
  public record Info(int rgb, int flags) {
    public boolean invisible() {
      return (flags & INVISIBLE) != 0;
    }

    public boolean water() {
      return (flags & WATER) != 0;
    }
  }

  /** Biom-Farben (0xRRGGBB). */
  public record Biome(int grass, int foliage, int water) {
  }

  static final Info AIR = new Info(0, INVISIBLE);
  static final Biome PLAINS = new Biome(0x91BD59, 0x77AB2F, 0x3F76E4);

  private static final Map<String, Info> EXACT = new HashMap<>();
  private static final Map<String, Biome> BIOMES = new HashMap<>();
  private static final Map<String, Info> CACHE = new ConcurrentHashMap<>();

  private static final String[] DYES = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink",
      "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
  private static final int[] DYE_WOOL = {0xE9ECEC, 0xF07613, 0xBD44B3, 0x3AAFD9, 0xF8C527, 0x70B919, 0xED8DAC,
      0x3E4447, 0x8E8E86, 0x158991, 0x792AAC, 0x35399D, 0x724728, 0x546D1B, 0xA12722, 0x141519};
  private static final int[] DYE_TERRACOTTA = {0xD1B1A1, 0xA15325, 0x95586C, 0x716C89, 0xBA8523, 0x677534, 0xA14E4E,
      0x392A23, 0x876A61, 0x575B5B, 0x764656, 0x4A3B5B, 0x4D3323, 0x4C532A, 0x8F3D2E, 0x251610};

  private static final String[][] WOODS = {
      {"pale_oak", "E4D9D6"}, {"dark_oak", "42290F"}, {"oak", "A2834F"}, {"spruce", "735531"}, {"birch", "C0AF79"},
      {"jungle", "A0734D"}, {"acacia", "A85A32"}, {"mangrove", "763631"}, {"cherry", "E2B2AC"}, {"bamboo", "C2AF52"},
      {"crimson", "653147"}, {"warped", "2B6963"}};

  static {
    // --- unsichtbar: Luft und Kleinkram, durch den man auf den Boden darunter schaut
    for (String s : new String[] {"air", "cave_air", "void_air", "barrier", "light", "structure_void", "moving_piston",
        "glass", "glass_pane", "tinted_glass", "torch", "wall_torch", "soul_torch", "soul_wall_torch", "redstone_torch",
        "redstone_wall_torch", "redstone_wire", "tripwire", "tripwire_hook", "string", "lever", "rail", "powered_rail",
        "detector_rail", "activator_rail", "ladder", "short_grass", "grass", "fern", "dead_bush", "dandelion", "poppy",
        "blue_orchid", "allium", "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip", "oxeye_daisy",
        "cornflower", "lily_of_the_valley", "wither_rose", "torchflower", "pink_petals", "wildflowers", "leaf_litter",
        "short_dry_grass", "tall_dry_grass", "firefly_bush", "bush", "cobweb", "end_rod", "lightning_rod", "chain",
        "iron_chain", "flower_pot", "scaffolding", "brown_mushroom", "red_mushroom", "crimson_roots", "warped_roots",
        "nether_sprouts", "crimson_fungus", "warped_fungus", "glow_lichen", "sculk_vein", "candle", "repeater",
        "comparator", "skeleton_skull", "player_head", "hanging_roots", "spore_blossom", "pointed_dripstone",
        "small_amethyst_bud", "medium_amethyst_bud", "large_amethyst_bud", "amethyst_cluster", "structure_block",
        "jigsaw", "nether_portal", "end_gateway", "fire", "soul_fire", "frogspawn", "turtle_egg", "sea_pickle",
        "resin_clump"}) {
      put(s, 0, INVISIBLE);
    }
    // --- Wasser & Unterwasserpflanzen (bekommen die Wasserfarbe des Bioms)
    for (String s : new String[] {"water", "bubble_column", "seagrass", "tall_seagrass", "kelp", "kelp_plant"}) {
      put(s, 0x3F76E4, WATER);
    }
    // --- Gras & Laub mit Biom-Tönung
    put("grass_block", 0, TINT_GRASS);
    put("tall_grass", 0, TINT_GRASS);
    put("large_fern", 0, TINT_GRASS);
    put("sugar_cane", 0, TINT_GRASS);
    put("vine", 0, TINT_FOLIAGE);
    for (String s : new String[] {"oak_leaves", "dark_oak_leaves", "jungle_leaves", "acacia_leaves", "mangrove_leaves"}) {
      put(s, 0, TINT_FOLIAGE);
    }
    put("spruce_leaves", 0x619961, 0);
    put("birch_leaves", 0x80A755, 0);
    put("cherry_leaves", 0xE8B1C9, 0);
    put("azalea_leaves", 0x5A7224, 0);
    put("flowering_azalea_leaves", 0x6D7B3A, 0);
    put("pale_oak_leaves", 0xA1A39D, 0);
    put("azalea", 0x667D30, 0);
    put("flowering_azalea", 0x737A4C, 0);
    put("lily_pad", 0x208030, 0);
    // --- Boden
    hex("dirt", "866043");
    hex("coarse_dirt", "77553B");
    hex("rooted_dirt", "90684C");
    hex("podzol", "5B3F18");
    hex("mycelium", "6F6265");
    hex("dirt_path", "947A41");
    hex("farmland", "8F6644");
    hex("mud", "3C393D");
    hex("packed_mud", "8E6B50");
    hex("mud_bricks", "89684F");
    hex("clay", "A0A6B3");
    hex("gravel", "847F7F");
    hex("suspicious_gravel", "847F7F");
    hex("sand", "DBCFA3");
    hex("suspicious_sand", "DBCFA3");
    hex("red_sand", "BE6621");
    hex("sandstone", "D8CB9B");
    hex("smooth_sandstone", "DFD4A6");
    hex("cut_sandstone", "D9CC9F");
    hex("red_sandstone", "B5621F");
    hex("moss_block", "596E2D");
    hex("moss_carpet", "596E2D");
    hex("pale_moss_block", "6B7069");
    hex("pale_moss_carpet", "6B7069");
    hex("snow", "F9FEFE");
    hex("snow_block", "F9FEFE");
    hex("powder_snow", "F8FDFD");
    hex("ice", "91B7FD");
    hex("frosted_ice", "91B7FD");
    hex("packed_ice", "8DB4FA");
    hex("blue_ice", "74A7FD");
    // --- Stein
    hex("stone", "7D7D7D");
    hex("smooth_stone", "9E9E9E");
    hex("cobblestone", "7A7A7A");
    hex("mossy_cobblestone", "6E7A61");
    hex("stone_bricks", "7A7979");
    hex("mossy_stone_bricks", "73796A");
    hex("andesite", "888889");
    hex("polished_andesite", "848685");
    hex("diorite", "BCBCBC");
    hex("polished_diorite", "C1C1C3");
    hex("granite", "956756");
    hex("polished_granite", "9A6A59");
    hex("deepslate", "505053");
    hex("cobbled_deepslate", "4D4D50");
    hex("tuff", "6C6D66");
    hex("calcite", "DFE0DC");
    hex("dripstone_block", "866B5C");
    hex("bedrock", "555555");
    hex("obsidian", "0F0B19");
    hex("crying_obsidian", "200A3C");
    hex("bricks", "976253");
    hex("terracotta", "985E43");
    hex("prismarine", "63A398");
    hex("prismarine_bricks", "63AB9E");
    hex("dark_prismarine", "33584D");
    hex("sea_lantern", "ACC8BE");
    hex("quartz_block", "EBE5DE");
    hex("smooth_quartz", "EBE5DE");
    hex("amethyst_block", "8662BF");
    hex("budding_amethyst", "8662BF");
    hex("sculk", "0D1E24");
    hex("sculk_catalyst", "0F2026");
    hex("sculk_sensor", "075D6F");
    hex("sculk_shrieker", "C6CDA9");
    // --- Erze & Metall
    hex("iron_block", "DCDCDC");
    hex("gold_block", "F6D03D");
    hex("diamond_block", "62EDE4");
    hex("emerald_block", "2ACB57");
    hex("lapis_block", "1E438C");
    hex("redstone_block", "AF1805");
    hex("coal_block", "101010");
    hex("netherite_block", "423D3F");
    hex("raw_iron_block", "A6876B");
    hex("raw_gold_block", "DDA92E");
    hex("raw_copper_block", "9A6A4F");
    hex("ancient_debris", "5F4039");
    // --- Natur
    hex("cactus", "5B8C2E");
    hex("pumpkin", "C67619");
    hex("carved_pumpkin", "C67619");
    hex("jack_o_lantern", "D69626");
    hex("melon", "6F9119");
    hex("hay_block", "A68B0C");
    hex("bamboo", "5D8C24");
    hex("bamboo_block", "7F9131");
    hex("big_dripleaf", "6F9532");
    hex("small_dripleaf", "6F9532");
    hex("sweet_berry_bush", "3F5E30");
    hex("wheat", "B49A3C");
    hex("carrots", "6A9A2C");
    hex("potatoes", "6A9A2C");
    hex("beetroots", "5D8B2C");
    hex("melon_stem", "5D8B2C");
    hex("pumpkin_stem", "5D8B2C");
    hex("cocoa", "8A5A2B");
    hex("brown_mushroom_block", "956F51");
    hex("red_mushroom_block", "C82E2D");
    hex("mushroom_stem", "CBC4B9");
    hex("bee_nest", "C9A34A");
    hex("beehive", "B69353");
    hex("honey_block", "FBBA2F");
    hex("slime_block", "6FC05B");
    hex("sponge", "C3C04A");
    hex("wet_sponge", "AAAA3F");
    hex("tnt", "DB441A");
    hex("mangrove_roots", "4A3B26");
    hex("muddy_mangrove_roots", "45402F");
    hex("dried_kelp_block", "323C28");
    hex("chorus_plant", "5E395E");
    hex("chorus_flower", "977897");
    hex("creaking_heart", "6E5D4B");
    // --- Nether & End
    hex("netherrack", "622626");
    hex("nether_bricks", "2C161A");
    hex("red_nether_bricks", "450709");
    hex("nether_wart_block", "732A2A");
    hex("warped_wart_block", "167879");
    hex("crimson_nylium", "822222");
    hex("warped_nylium", "2B7265");
    hex("soul_sand", "513E32");
    hex("soul_soil", "4C3A2E");
    hex("basalt", "505154");
    hex("polished_basalt", "5A5A5E");
    hex("smooth_basalt", "48484E");
    hex("blackstone", "2A2328");
    hex("magma_block", "8E3F1F");
    hex("glowstone", "AB8654");
    hex("shroomlight", "F09246");
    hex("nether_gold_ore", "73372A");
    hex("nether_quartz_ore", "755653");
    hex("lava", "CF5B14");
    hex("end_stone", "DBDE9E");
    hex("end_stone_bricks", "DAE0A2");
    hex("purpur_block", "A97DA9");
    hex("purpur_pillar", "AB81AB");
    hex("dragon_egg", "0C0910");
    hex("end_portal_frame", "5B7861");
    hex("end_portal", "0F0B19");
    // --- Biome (Gras, Laub, Wasser)
    biome("0x91BD59 0x77AB2F 0x3F76E4", "plains", "sunflower_plains", "river", "lush_caves", "dripstone_caves",
        "deep_dark", "the_void");
    biome("0x91BD59 0x77AB2F 0x3F76E4", "ocean", "deep_ocean");
    biome("0x83BB6D 0x63A948 0x0E4ECF", "meadow");
    biome("0x79C05A 0x59AE30 0x3F76E4", "forest", "flower_forest");
    biome("0x88BB67 0x6BA941 0x3F76E4", "birch_forest", "old_growth_birch_forest");
    biome("0x507A32 0x59AE30 0x3F76E4", "dark_forest");
    biome("0x778272 0x878D76 0x76889D", "pale_garden");
    biome("0x86B783 0x68A464 0x3F76E4", "taiga");
    biome("0x86B87F 0x68A55F 0x3F76E4", "old_growth_pine_taiga", "old_growth_spruce_taiga");
    biome("0x80B497 0x60A17B 0x3D57D6", "snowy_taiga", "grove", "snowy_slopes", "jagged_peaks", "frozen_peaks");
    biome("0x80B497 0x60A17B 0x3938C9", "snowy_plains", "ice_spikes", "frozen_river");
    biome("0x83B593 0x64A278 0x3D57D6", "snowy_beach");
    biome("0x9ABE4B 0x82AC1E 0x3F76E4", "stony_peaks");
    biome("0x8AB689 0x6DA36B 0x3F76E4", "windswept_hills", "windswept_forest", "windswept_gravelly_hills",
        "stony_shore");
    biome("0x59C93C 0x30BB0B 0x3F76E4", "jungle", "bamboo_jungle");
    biome("0x64C73F 0x3EB80F 0x3F76E4", "sparse_jungle");
    biome("0xBFB755 0xAEA42A 0x3F76E4", "savanna", "savanna_plateau", "windswept_savanna", "desert");
    biome("0x90814D 0x9E814D 0x3F76E4", "badlands", "eroded_badlands", "wooded_badlands");
    biome("0x6A7039 0x6A7039 0x617B64", "swamp");
    biome("0x6A7039 0x8DB127 0x3A7A6A", "mangrove_swamp");
    biome("0x91BD59 0x77AB2F 0x157CC7", "beach");
    biome("0x55C93F 0x2BBB0F 0x3F76E4", "mushroom_fields");
    biome("0xB6DB61 0xB6DB61 0x5DB7EF", "cherry_grove");
    biome("0x8EB971 0x71A74D 0x43D5EE", "warm_ocean");
    biome("0x8EB971 0x71A74D 0x45ADF2", "lukewarm_ocean", "deep_lukewarm_ocean");
    biome("0x8EB971 0x71A74D 0x3D57D6", "cold_ocean", "deep_cold_ocean");
    biome("0x80B497 0x60A17B 0x3938C9", "frozen_ocean", "deep_frozen_ocean");
    loadTable();
  }

  /**
   * Genaue Farben aus map/blocks.txt (aus MCA Selector, MIT-Lizenz). Eigene Regeln für
   * unsichtbaren Kleinkram und Wasserpflanzen gehen vor – das sieht auf der Karte ruhiger aus.
   */
  private static void loadTable() {
    try (java.io.InputStream in = BlockColors.class.getResourceAsStream("/map/blocks.txt")) {
      if (in == null) {
        return;
      }
      for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
        if (line.isBlank() || line.startsWith("#")) {
          continue;
        }
        String[] p = line.trim().split(" ");
        if (line.startsWith("@") && p.length >= 4) {
          BIOMES.put(p[0].substring(1), new Biome(Integer.parseInt(p[1], 16), Integer.parseInt(p[2], 16),
              Integer.parseInt(p[3], 16)));
          continue;
        }
        if (p.length < 2) {
          continue;
        }
        Info mine = EXACT.get(p[0]);
        if (mine != null && (mine.invisible() || mine.water())) {
          continue;
        }
        String f = p.length > 2 ? p[2] : "";
        int flags = (f.contains("I") ? INVISIBLE : 0) | (f.contains("W") ? WATER : 0)
            | (f.contains("G") ? TINT_GRASS : 0) | (f.contains("F") ? TINT_FOLIAGE : 0);
        EXACT.put(p[0], new Info(Integer.parseInt(p[1], 16), flags));
      }
    } catch (java.io.IOException | RuntimeException e) {
      // ohne Tabelle bleiben die eingebauten Näherungen
    }
  }

  /** Färbt eine Graustufen-Textur mit einer Biom-Farbe (wie Minecraft). */
  public static int tint(int base, int tint) {
    if (base == 0) {
      return tint; // eingebaute Näherung ohne Textur
    }
    int r = ((tint >> 16) & 0xFF) * ((base >> 16) & 0xFF) >> 8;
    int g = ((tint >> 8) & 0xFF) * ((base >> 8) & 0xFF) >> 8;
    int b = (tint & 0xFF) * (base & 0xFF) >> 8;
    return r << 16 | g << 8 | b;
  }

  private BlockColors() {
  }

  private static void put(String id, int rgb, int flags) {
    EXACT.put(id, new Info(rgb, flags));
  }

  private static void hex(String id, String rgb) {
    put(id, Integer.parseInt(rgb, 16), 0);
  }

  private static void biome(String colors, String... ids) {
    String[] c = colors.split(" ");
    Biome b = new Biome(Integer.decode(c[0]), Integer.decode(c[1]), Integer.decode(c[2]));
    for (String id : ids) {
      BIOMES.put(id, b);
    }
  }

  /** Biom-Farben; unbekannte Biome (Mods) wie Ebene. */
  public static Biome biome(String name) {
    if (name == null) {
      return PLAINS;
    }
    String id = name.startsWith("minecraft:") ? name.substring(10) : name;
    Biome b = BIOMES.get(id);
    if (b != null) {
      return b;
    }
    // Mod-Biome grob einordnen
    String l = id.toLowerCase(Locale.ROOT);
    if (l.contains("snow") || l.contains("frozen") || l.contains("ice") || l.contains("tundra")) {
      return BIOMES.get("snowy_plains");
    }
    if (l.contains("desert") || l.contains("savanna") || l.contains("dune")) {
      return BIOMES.get("desert");
    }
    if (l.contains("swamp") || l.contains("marsh") || l.contains("bog")) {
      return BIOMES.get("swamp");
    }
    if (l.contains("jungle") || l.contains("tropic") || l.contains("rainforest")) {
      return BIOMES.get("jungle");
    }
    if (l.contains("taiga") || l.contains("conifer") || l.contains("pine")) {
      return BIOMES.get("taiga");
    }
    if (l.contains("forest") || l.contains("wood")) {
      return BIOMES.get("forest");
    }
    return PLAINS;
  }

  /** Ist das ein bekannter Vanilla-Block (für "platzierte Blöcke" in der Spielerstatistik)? */
  public static boolean knownBlock(String name) {
    if (name == null || !name.startsWith("minecraft:")) {
      return false;
    }
    return EXACT.containsKey(name.substring(10));
  }

  /** Farbe für "minecraft:stone", "create:andesite_casing" usw. */
  public static Info of(String name) {
    if (name == null) {
      return AIR;
    }
    Info cached = CACHE.get(name);
    if (cached != null) {
      return cached;
    }
    Info i = compute(name);
    if (CACHE.size() < 20_000) {
      CACHE.put(name, i);
    }
    return i;
  }

  private static Info compute(String name) {
    int colon = name.indexOf(':');
    boolean vanilla = colon < 0 || name.startsWith("minecraft:");
    String id = (colon < 0 ? name : name.substring(colon + 1)).toLowerCase(Locale.ROOT);
    Info exact = EXACT.get(id);
    if (exact != null && (vanilla || exact.invisible() || exact.water())) {
      return exact;
    }
    // Varianten derselben Familie: Treppen, Stufen, Mauern …
    String base = id.replaceAll("_(stairs|slab|wall|fence_gate|fence|pressure_plate|button|door|trapdoor|carpet)$", "")
        .replaceAll("^(waxed_|infested_|chiseled_|cracked_|polished_|cut_|smooth_)+", "");
    if (!base.equals(id)) {
      Info b = EXACT.get(base);
      if (b == null && base.endsWith("_brick")) {
        b = EXACT.get(base + "s");
      }
      if (b != null && !b.invisible()) {
        return b;
      }
    }
    boolean flat = id.endsWith("_carpet") || id.endsWith("_pressure_plate"); // zeigen ihr Material
    if (!flat && (id.contains("sign") || id.contains("banner") || id.endsWith("_button") || id.contains("torch")
        || id.contains("candle") || id.endsWith("_rail") || id.endsWith("_head") || id.endsWith("_skull")
        || (id.contains("flower") && !id.contains("block")) || id.endsWith("_sapling") || id.endsWith("_tulip")
        || (id.endsWith("_roots") && !id.contains("mangrove")) || id.endsWith("_bud") || id.endsWith("_coral")
        || id.endsWith("_coral_fan") || id.endsWith("_coral_wall_fan") || id.endsWith("glass_pane")
        || id.endsWith("_glass"))) {
      return AIR;
    }
    if (id.contains("water")) {
      return new Info(0x3F76E4, WATER);
    }
    if (id.contains("lava")) {
      return new Info(0xCF5B14, 0);
    }
    // Farben (Wolle, Beton, Terrakotta, Glas …)
    for (int d = DYES.length - 1; d >= 0; d--) {
      if (id.startsWith(DYES[d] + "_")) {
        if (id.contains("terracotta")) {
          return new Info(DYE_TERRACOTTA[d], 0);
        }
        int c = DYE_WOOL[d];
        if (id.contains("concrete") && !id.contains("powder")) {
          c = darken(c, 0.9);
        }
        return new Info(c, 0);
      }
    }
    if (id.contains("leaves") || id.contains("leaf") && !id.contains("litter")) {
      return vanilla ? new Info(0, TINT_FOLIAGE) : new Info(0x4A7A2A, 0);
    }
    for (String[] w : WOODS) {
      if (id.contains(w[0]) && (id.contains("log") || id.contains("wood") || id.contains("plank") || id.contains("stem")
          || id.contains("hyphae") || id.contains("stairs") || id.contains("slab") || id.contains("fence")
          || id.contains("door") || id.contains("boat") || id.contains("mosaic") || id.contains("shelf"))) {
        return new Info(Integer.parseInt(w[1], 16), 0);
      }
    }
    if (id.contains("copper")) {
      return new Info(id.contains("oxidized") ? 0x52A285 : id.contains("weathered") ? 0x6D915F
          : id.contains("exposed") ? 0xA17E68 : 0xC06B4F, 0);
    }
    if (id.startsWith("deepslate") || id.contains("deepslate")) {
      return new Info(0x505053, 0);
    }
    if (id.contains("blackstone")) {
      return new Info(0x2A2328, 0);
    }
    if (id.contains("end_stone")) {
      return new Info(0xDBDE9E, 0);
    }
    if (id.contains("purpur")) {
      return new Info(0xA97DA9, 0);
    }
    if (id.contains("prismarine")) {
      return new Info(0x63A398, 0);
    }
    if (id.contains("quartz")) {
      return new Info(0xEBE5DE, 0);
    }
    if (id.contains("sandstone")) {
      return new Info(id.contains("red") ? 0xB5621F : 0xD8CB9B, 0);
    }
    if (id.contains("nether_brick")) {
      return new Info(id.contains("red") ? 0x450709 : 0x2C161A, 0);
    }
    if (id.contains("tuff")) {
      return new Info(0x6C6D66, 0);
    }
    if (id.contains("mud_brick")) {
      return new Info(0x89684F, 0);
    }
    if (id.contains("resin")) {
      return new Info(0xD9631C, 0);
    }
    // ab hier v. a. Blöcke aus Mods – nach Schlüsselwörtern
    String[][] words = {
        // Technik zuerst – "andesite_casing" ist ein Gehäuse, kein Andesit
        {"casing", "9C9E91"}, {"machine", "8A8F94"}, {"pipe", "8A8F94"}, {"cable", "5A5A5A"}, {"tank", "8A8F94"},
        {"conveyor", "4D4D4D"}, {"belt", "3A3A3A"}, {"solar", "273A5C"}, {"generator", "8A8F94"},
        {"grass", "TINT"}, {"snow", "F9FEFE"}, {"ice", "91B7FD"}, {"sand", "DBCFA3"}, {"gravel", "847F7F"},
        {"clay", "A0A6B3"}, {"dirt", "866043"}, {"mud", "3C393D"}, {"soil", "6B4F35"}, {"farmland", "8F6644"},
        {"moss", "596E2D"}, {"_ore", "7D7D7D"}, {"cobble", "7A7A7A"}, {"brick", "976253"}, {"stone", "7D7D7D"},
        {"rock", "7D7D7D"}, {"slate", "5E5E62"}, {"marble", "E4E2DD"}, {"limestone", "CEC4A5"}, {"basalt", "505154"},
        {"granite", "956756"}, {"andesite", "888889"}, {"diorite", "BCBCBC"}, {"obsidian", "0F0B19"},
        {"log", "6B5332"}, {"wood", "A2834F"}, {"plank", "A2834F"}, {"crop", "6A9A2C"}, {"bush", "3F5E30"},
        {"vine", "TINTF"}, {"mushroom", "956F51"}, {"pumpkin", "C67619"}, {"gold", "F6D03D"}, {"iron", "C8C8C8"},
        {"steel", "8E9396"}, {"aluminum", "D0D3D5"}, {"aluminium", "D0D3D5"}, {"tin", "D6DAE0"}, {"zinc", "B8C4BC"},
        {"silver", "D3DDE3"}, {"lead", "57586E"}, {"nickel", "D8D6B0"}, {"uranium", "4E7B3A"}, {"diamond", "62EDE4"},
        {"emerald", "2ACB57"}, {"ruby", "B32A3A"}, {"sapphire", "2A4EB3"}, {"redstone", "AF1805"}, {"coal", "1E1E1E"},
        {"glass", "INV"}, {"panel", "8A8F94"},
        {"concrete", "8E8E86"}, {"wool", "E9ECEC"}, {"terracotta", "985E43"}, {"hay", "A68B0C"}, {"netherrack", "622626"},
        {"nylium", "822222"}, {"crystal", "B9A6E6"}, {"amethyst", "8662BF"}, {"salt", "E8E4DC"}, {"ash", "6E6A66"}};
    for (String[] w : words) {
      if (id.contains(w[0])) {
        return switch (w[1]) {
          case "TINT" -> new Info(0, TINT_GRASS);
          case "TINTF" -> new Info(0, TINT_FOLIAGE);
          case "INV" -> AIR;
          default -> new Info(Integer.parseInt(w[1], 16), 0);
        };
      }
    }
    if (exact != null) {
      return exact;
    }
    // ganz unbekannt: neutrales Grau mit leichter, stabiler Variation
    int v = 0x80 + (Math.floorMod(id.hashCode(), 24) - 12);
    return new Info(v << 16 | v << 8 | (v + 4), 0);
  }

  static int darken(int rgb, double f) {
    int r = (int) Math.min(255, ((rgb >> 16) & 0xFF) * f);
    int g = (int) Math.min(255, ((rgb >> 8) & 0xFF) * f);
    int b = (int) Math.min(255, (rgb & 0xFF) * f);
    return r << 16 | g << 8 | b;
  }

  /** a*(1-t) + b*t */
  static int mix(int a, int b, double t) {
    int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
    int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
    int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
    return r << 16 | g << 8 | bl;
  }
}
