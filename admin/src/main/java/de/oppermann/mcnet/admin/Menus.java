package de.oppermann.mcnet.admin;

import de.oppermann.mcnet.admin.enchant.CustomEnchant;
import de.oppermann.mcnet.admin.enchant.CustomEnchants;
import de.oppermann.mcnet.admin.enchant.Enchanting;
import de.oppermann.mcnet.admin.ui.Gui;
import de.oppermann.mcnet.admin.ui.Prompt;
import de.oppermann.mcnet.admin.ui.Text;
import de.oppermann.mcnet.common.GameRuleTable;
import de.oppermann.mcnet.common.I18n;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

/** Die Menüs von /admin. */
final class Menus {

  private static final List<String> DIFFICULTIES = GameRuleTable.DIFFICULTIES;
  private static final int PAGE = 36;

  private final AdminPlugin plugin;

  Menus(AdminPlugin plugin) {
    this.plugin = plugin;
  }

  // ---------------------------------------------------------------- Hauptmenü

  void main(Player p) {
    Gui gui = new Gui(3, I18n.tr("menu.title"));
    gui.set(10, Text.item(Material.COMPARATOR, I18n.tr("menu.rules"), I18n.tr("menu.rules_lore")), this::rules);
    gui.set(12, Text.item(Material.PLAYER_HEAD, I18n.tr("menu.players"), I18n.tr("menu.players_lore")), this::players);
    gui.set(14, Text.item(Material.SKELETON_SKULL, I18n.tr("menu.heads"), I18n.tr("menu.heads_lore")), this::heads);
    gui.set(16, Text.item(Material.ENCHANTED_BOOK, I18n.tr("menu.enchant"), I18n.tr("menu.enchant_lore")),
        pl -> enchant(pl, 0));
    gui.set(22, Text.item(Material.BARRIER, I18n.tr("menu.close")), Player::closeInventory);
    gui.open(p);
  }

  // ---------------------------------------------------------------- Spielregeln

  void rules(Player p) {
    ServerRules sr = plugin.rules();
    Gui gui = new Gui(6, I18n.tr("rules.title"));
    String diff = sr.difficulty();
    int di = Math.max(0, DIFFICULTIES.indexOf(diff));
    String next = DIFFICULTIES.get((di + 1) % DIFFICULTIES.size());
    gui.set(1, Text.item(Material.IRON_SWORD, I18n.tr("rules.difficulty", "value", I18n.tr("rules.difficulty." + (diff == null ? "normal" : diff))),
        I18n.tr("rules.click_next", "value", I18n.tr("rules.difficulty." + next))),
        pl -> command(pl, "difficulty " + next));
    gui.set(3, Text.item(Material.SUNFLOWER, I18n.tr("rules.time.day")), pl -> command(pl, "time set day"));
    gui.set(4, Text.item(Material.CLOCK, I18n.tr("rules.time.noon")), pl -> command(pl, "time set noon"));
    gui.set(5, Text.item(Material.BLACK_DYE, I18n.tr("rules.time.night")), pl -> command(pl, "time set night"));
    gui.set(7, Text.item(Material.LIGHT_BLUE_DYE, I18n.tr("rules.weather.clear")), pl -> command(pl, "weather clear"));
    gui.set(8, Text.item(Material.WATER_BUCKET, I18n.tr("rules.weather.rain")), pl -> command(pl, "weather rain"));
    int slot = 9;
    for (ServerRules.Value v : sr.read()) {
      if (slot >= 45) {
        break;
      }
      GameRuleTable.Rule r = v.rule();
      String label = r.label();
      String defLine = v.value().equals(r.fallback()) ? "" : I18n.tr("rules.default", "value", r.fallback());
      if (!r.number()) {
        boolean on = "true".equals(v.value());
        gui.set(slot++, Text.item(on ? Material.LIME_DYE : Material.GRAY_DYE, (on ? "<green>" : "<gray>") + Text.esc(label),
            on ? I18n.tr("rules.on") : I18n.tr("rules.off"), I18n.tr("rules.click_toggle"), defLine),
            pl -> setRule(pl, r, String.valueOf(!on)));
      } else {
        gui.set(slot++, Text.item(Material.COMPARATOR, "<aqua>" + Text.esc(label),
            I18n.tr("rules.value", "value", v.value()), I18n.tr("rules.click_number", "max", r.max()), defLine),
            pl -> Prompt.ask(plugin, pl, label, I18n.tr("rules.number_label", "max", r.max()), v.value(),
                "/admin rule " + r.id() + " ", val -> setRule(pl, r, val)));
      }
    }
    gui.set(45, Text.item(Material.ARROW, I18n.tr("menu.back")), this::main);
    gui.set(53, Text.item(Material.CLOCK, I18n.tr("menu.refresh")), this::rules);
    gui.open(p);
  }

  void setRule(Player p, GameRuleTable.Rule r, String value) {
    String v = r.normalize(value);
    if (v == null) {
      Text.error(p, r.number() ? I18n.tr("rules.number_range", "rule", r.label(), "max", r.max())
          : I18n.tr("rules.on_or_off", "rule", r.label()));
      return;
    }
    String err = plugin.rules().set(r, v);
    if (err != null) {
      Text.error(p, I18n.tr("rules.failed", "text", Text.esc(err)));
    } else {
      plugin.getLogger().info(p.getName() + ": gamerule " + r.id() + " = " + v);
    }
    rules(p);
  }

  private void command(Player p, String cmd) {
    String err = plugin.rules().command(cmd);
    if (err != null) {
      Text.error(p, I18n.tr("rules.failed", "text", Text.esc(err)));
    } else {
      plugin.getLogger().info(p.getName() + ": " + cmd);
    }
    rules(p);
  }

  // ---------------------------------------------------------------- Spieler

  void players(Player p) {
    Gui gui = new Gui(6, I18n.tr("players.title", "count", Bukkit.getOnlinePlayers().size()));
    int slot = 0;
    for (Player t : Bukkit.getOnlinePlayers()) {
      if (slot >= 45) {
        break;
      }
      String name = t.getName();
      gui.set(slot++, Text.named(head(t), "<white>" + Text.esc(name),
          I18n.tr("players.mode", "mode", I18n.tr("gamemode." + t.getGameMode().name().toLowerCase(java.util.Locale.ROOT))),
          I18n.tr("players.health", "health", Math.round(t.getHealth()), "food", t.getFoodLevel()),
          I18n.tr("players.click")), pl -> player(pl, name));
    }
    gui.set(45, Text.item(Material.ARROW, I18n.tr("menu.back")), this::main);
    gui.set(53, Text.item(Material.CLOCK, I18n.tr("menu.refresh")), this::players);
    gui.open(p);
  }

  private static ItemStack head(Player t) {
    ItemStack it = new ItemStack(Material.PLAYER_HEAD);
    if (it.getItemMeta() instanceof SkullMeta m) {
      m.setOwningPlayer(t);
      it.setItemMeta(m);
    }
    return it;
  }

  void player(Player p, String name) {
    Player t = online(p, name);
    if (t == null) {
      return;
    }
    Gui gui = new Gui(3, I18n.tr("player.title", "name", Text.esc(name)));
    gui.set(4, Text.named(head(t), "<white><b>" + Text.esc(name)), null);
    gui.set(10, Text.item(Material.CHEST, I18n.tr("player.inventory"), I18n.tr("player.inventory_lore")),
        pl -> withTarget(pl, name, x -> pl.openInventory(x.getInventory())));
    gui.set(11, Text.item(Material.ENDER_CHEST, I18n.tr("player.enderchest"), I18n.tr("player.inventory_lore")),
        pl -> withTarget(pl, name, x -> pl.openInventory(x.getEnderChest())));
    gui.set(12, Text.item(Material.GOLDEN_APPLE, I18n.tr("player.heal"), I18n.tr("player.heal_lore")),
        pl -> withTarget(pl, name, x -> {
          heal(x);
          Text.ok(pl, I18n.tr("player.healed", "name", Text.esc(name)));
          player(pl, name);
        }));
    GameMode next = switch (t.getGameMode()) {
      case SURVIVAL -> GameMode.CREATIVE;
      case CREATIVE -> GameMode.ADVENTURE;
      case ADVENTURE -> GameMode.SPECTATOR;
      default -> GameMode.SURVIVAL;
    };
    gui.set(13, Text.item(Material.GRASS_BLOCK,
        I18n.tr("player.gamemode", "mode", I18n.tr("gamemode." + t.getGameMode().name().toLowerCase(java.util.Locale.ROOT))),
        I18n.tr("rules.click_next", "value", I18n.tr("gamemode." + next.name().toLowerCase(java.util.Locale.ROOT)))),
        pl -> withTarget(pl, name, x -> {
          x.setGameMode(next);
          player(pl, name);
        }));
    gui.set(14, Text.item(Material.ENDER_PEARL, I18n.tr("player.tp_to")), pl -> withTarget(pl, name, x -> {
      pl.closeInventory();
      pl.teleport(x.getLocation());
    }));
    gui.set(15, Text.item(Material.LEAD, I18n.tr("player.tp_here")), pl -> withTarget(pl, name, x -> {
      pl.closeInventory();
      x.teleport(pl.getLocation());
    }));
    gui.set(16, Text.item(Material.PLAYER_HEAD, I18n.tr("player.get_head")), pl -> withTarget(pl, name, x -> {
      give(pl, head(x));
    }));
    gui.set(18, Text.item(Material.ARROW, I18n.tr("menu.back")), this::players);
    gui.open(p);
  }

  static void heal(Player x) {
    try {
      AttributeInstance max = x.getAttribute(Attribute.MAX_HEALTH);
      x.setHealth(max == null ? 20 : max.getValue());
    } catch (LinkageError | IllegalArgumentException e) {
      x.setHealth(Math.max(x.getHealth(), 1)); // sehr alte Server ohne MAX_HEALTH: Leben lassen, Rest heilt
    }
    x.setFoodLevel(20);
    x.setSaturation(20f);
    x.setFireTicks(0);
  }

  private Player online(Player p, String name) {
    Player t = Bukkit.getPlayerExact(name);
    if (t == null) {
      Text.error(p, I18n.tr("player.offline", "name", Text.esc(name)));
      p.closeInventory();
    }
    return t;
  }

  private void withTarget(Player p, String name, java.util.function.Consumer<Player> action) {
    Player t = online(p, name);
    if (t != null) {
      action.accept(t);
    }
  }

  static void give(Player p, ItemStack item) {
    for (ItemStack rest : p.getInventory().addItem(item).values()) {
      p.getWorld().dropItem(p.getLocation(), rest);
    }
    Text.ok(p, I18n.tr("give.done"));
  }

  // ---------------------------------------------------------------- Köpfe

  void heads(Player p) {
    Gui gui = new Gui(6, I18n.tr("heads.title"));
    int slot = 0;
    for (Player t : Bukkit.getOnlinePlayers()) {
      if (slot >= 36) {
        break;
      }
      gui.set(slot++, Text.named(head(t), "<white>" + Text.esc(t.getName()), I18n.tr("heads.click_get")),
          pl -> give(pl, head(t)));
    }
    gui.set(47, Text.item(Material.NAME_TAG, I18n.tr("heads.by_name"), I18n.tr("heads.by_name_lore")),
        pl -> Prompt.ask(plugin, pl, I18n.tr("heads.by_name"), I18n.tr("heads.name_label"), "", "/admin head ",
            v -> headCommand(pl, v)));
    gui.set(51, Text.item(Material.PAINTING, I18n.tr("heads.by_texture"), I18n.tr("heads.by_texture_lore"),
        I18n.tr("heads.by_texture_lore2")),
        pl -> Prompt.ask(plugin, pl, I18n.tr("heads.by_texture"), I18n.tr("heads.texture_label"), "", "/admin head ",
            v -> headCommand(pl, v)));
    gui.set(45, Text.item(Material.ARROW, I18n.tr("menu.back")), this::main);
    gui.open(p);
  }

  /** Name → Spielerkopf, sonst Textur (Base64, Link oder Hash). */
  void headCommand(Player p, String input) {
    if (Heads.isName(input)) {
      Text.info(p, I18n.tr("heads.loading", "name", Text.esc(input)));
      Heads.ofPlayer(plugin, input, head -> give(p, Text.named(head, "<yellow>" + Text.esc(input))));
      return;
    }
    ItemStack head = Heads.ofTexture(input);
    if (head == null) {
      Text.error(p, I18n.tr("heads.unknown"));
      return;
    }
    give(p, Text.named(head, I18n.tr("heads.custom_name")));
  }

  // ---------------------------------------------------------------- Verzaubern

  void enchant(Player p, int page) {
    ItemStack hand = p.getInventory().getItemInMainHand();
    if (hand.getType().isAir()) {
      Text.error(p, I18n.tr("enchant.hold_item"));
      p.closeInventory();
      return;
    }
    List<Enchantment> all = Enchanting.all();
    List<CustomEnchant> custom = plugin.customEnchants().all();
    int total = all.size() + custom.size();
    int pages = Math.max(1, (total + PAGE - 1) / PAGE);
    int pg = Math.max(0, Math.min(page, pages - 1));
    Gui gui = new Gui(6, I18n.tr("enchant.title", "page", pg + 1, "pages", pages));
    gui.set(4, hand.clone(), null);
    Map<Enchantment, Integer> have = Enchanting.levels(hand);
    Map<String, Integer> haveCustom = plugin.customEnchants().levels(hand);
    int slot = 9;
    for (int i = pg * PAGE; i < Math.min(total, (pg + 1) * PAGE); i++) {
      int s = slot++;
      if (i < all.size()) {
        Enchantment e = all.get(i);
        Integer lv = have.get(e);
        gui.set(s, Text.item(lv != null ? Material.ENCHANTED_BOOK : Material.BOOK,
            (lv != null ? "<light_purple>" : "<white>") + Enchanting.nameTag(e) + (lv != null ? " " + CustomEnchants.roman(lv) : ""),
            I18n.tr("enchant.normal_max", "max", e.getMaxLevel()),
            e.canEnchantItem(hand) ? "" : I18n.tr("enchant.not_normally"),
            I18n.tr("enchant.click_level"), lv != null ? I18n.tr("enchant.shift_remove") : ""),
            pl -> Prompt.ask(plugin, pl, I18n.tr("enchant.level_title"), I18n.tr("enchant.level_label", "max", Enchanting.MAX_LEVEL),
                String.valueOf(lv != null ? lv : e.getMaxLevel()), "/admin enchant " + e.getKey().getKey() + " ",
                v -> applyVanilla(pl, e, v, pg)));
        if (lv != null) {
          gui.shift(s, pl -> {
            ItemStack h = pl.getInventory().getItemInMainHand();
            Enchanting.remove(h, e);
            pl.getInventory().setItemInMainHand(h);
            enchant(pl, pg);
          });
        }
      } else {
        CustomEnchant ce = custom.get(i - all.size());
        Integer lv = haveCustom.get(ce.id());
        gui.set(s, Text.item(Material.NETHER_STAR, "<gold>" + I18n.tr("customenchant." + ce.id() + ".name")
            + (lv != null ? " " + CustomEnchants.roman(lv) : ""), I18n.tr("customenchant." + ce.id() + ".description"),
            I18n.tr("enchant.normal_max", "max", ce.maxLevel()), I18n.tr("enchant.click_level"),
            lv != null ? I18n.tr("enchant.shift_remove") : ""),
            pl -> Prompt.ask(plugin, pl, I18n.tr("enchant.level_title"), I18n.tr("enchant.level_label", "max", Enchanting.MAX_LEVEL),
                String.valueOf(lv != null ? lv : ce.maxLevel()), "/admin enchant " + ce.id() + " ",
                v -> applyCustom(pl, ce, v, pg)));
        if (lv != null) {
          gui.shift(s, pl -> {
            ItemStack h = pl.getInventory().getItemInMainHand();
            plugin.customEnchants().set(h, ce, 0);
            pl.getInventory().setItemInMainHand(h);
            enchant(pl, pg);
          });
        }
      }
    }
    if (pg > 0) {
      gui.set(48, Text.item(Material.ARROW, I18n.tr("menu.prev")), pl -> enchant(pl, pg - 1));
    }
    if (pg < pages - 1) {
      gui.set(50, Text.item(Material.ARROW, I18n.tr("menu.next")), pl -> enchant(pl, pg + 1));
    }
    gui.set(45, Text.item(Material.ARROW, I18n.tr("menu.back")), this::main);
    gui.open(p);
  }

  static Integer level(Player p, String v) {
    try {
      int n = Integer.parseInt(v.strip());
      if (n >= 1 && n <= Enchanting.MAX_LEVEL) {
        return n;
      }
    } catch (NumberFormatException ignored) {
      // unten
    }
    Text.error(p, I18n.tr("enchant.bad_level", "max", Enchanting.MAX_LEVEL));
    return null;
  }

  void applyVanilla(Player p, Enchantment e, String value, int page) {
    Integer lv = level(p, value);
    ItemStack h = p.getInventory().getItemInMainHand();
    if (lv == null || h.getType().isAir()) {
      if (lv != null) {
        Text.error(p, I18n.tr("enchant.hold_item"));
      }
      return;
    }
    Enchanting.apply(h, e, lv);
    p.getInventory().setItemInMainHand(h);
    Text.ok(p, I18n.tr("enchant.done", "level", lv));
    if (page >= 0) {
      enchant(p, page);
    }
  }

  void applyCustom(Player p, CustomEnchant ce, String value, int page) {
    Integer lv = level(p, value);
    ItemStack h = p.getInventory().getItemInMainHand();
    if (lv == null || h.getType().isAir()) {
      if (lv != null) {
        Text.error(p, I18n.tr("enchant.hold_item"));
      }
      return;
    }
    plugin.customEnchants().set(h, ce, lv);
    p.getInventory().setItemInMainHand(h);
    Text.ok(p, I18n.tr("enchant.done", "level", lv));
    if (page >= 0) {
      enchant(p, page);
    }
  }
}
