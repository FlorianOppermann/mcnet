package de.oppermann.mcnet.admin;

import de.oppermann.mcnet.admin.enchant.CustomEnchant;
import de.oppermann.mcnet.admin.enchant.CustomEnchants;
import de.oppermann.mcnet.admin.enchant.Enchanting;
import de.oppermann.mcnet.admin.ui.Gui;
import de.oppermann.mcnet.admin.ui.Text;
import de.oppermann.mcnet.common.GameRuleTable;
import de.oppermann.mcnet.common.I18n;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * mcnet-admin: Admin-Menü für einzelne Spiel-Server (Paper/Purpur). Wird von mcnet mitgeliefert und
 * per Paket "admin" pro Server an- und ausgeschaltet.
 */
public final class AdminPlugin extends JavaPlugin implements Listener, TabExecutor {

  private final ServerRules rules = new ServerRules();
  private CustomEnchants customEnchants;
  private Menus menus;

  @Override
  public void onEnable() {
    I18n.reload(getClass().getClassLoader());
    customEnchants = new CustomEnchants(this);
    menus = new Menus(this);
    getServer().getPluginManager().registerEvents(this, this);
    getServer().getPluginManager().registerEvents(customEnchants, this);
    PluginCommand cmd = getCommand("admin");
    if (cmd != null) {
      cmd.setExecutor(this);
      cmd.setTabCompleter(this);
    }
  }

  ServerRules rules() {
    return rules;
  }

  CustomEnchants customEnchants() {
    return customEnchants;
  }

  // ---------------------------------------------------------------- Menü-Klicks

  @EventHandler
  public void onClick(InventoryClickEvent e) {
    if (e.getInventory().getHolder() instanceof Gui gui && e.getWhoClicked() instanceof Player p) {
      e.setCancelled(true);
      int raw = e.getRawSlot();
      if (raw >= 0 && raw < gui.size()) {
        Lang.run(p, () -> gui.click(p, raw, e.isShiftClick()));
      }
    }
  }

  @EventHandler
  public void onDrag(InventoryDragEvent e) {
    if (e.getInventory().getHolder() instanceof Gui) {
      e.setCancelled(true);
    }
  }

  // ---------------------------------------------------------------- /admin

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
    Lang.run(sender, () -> run(sender, a));
    return true;
  }

  private void run(CommandSender sender, String[] a) {
    if (!(sender instanceof Player p)) {
      Text.error(sender, I18n.tr("cmd.players_only"));
      return;
    }
    String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
    switch (sub) {
      case "" -> menus.main(p);
      case "rules", "regeln" -> menus.rules(p);
      case "players", "spieler" -> menus.players(p);
      case "heads", "koepfe" -> menus.heads(p);
      case "rule" -> {
        GameRuleTable.Rule r = a.length > 2 ? GameRuleTable.rule(a[1]) : null;
        if (r == null) {
          Text.error(p, I18n.tr("cmd.usage", "usage", "/admin rule <regel> <wert>"));
          return;
        }
        menus.setRule(p, r, a[2]);
      }
      case "invsee", "endersee" -> {
        Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : null;
        if (t == null) {
          Text.error(p, I18n.tr("player.offline", "name", a.length > 1 ? Text.esc(a[1]) : "?"));
          return;
        }
        p.openInventory(sub.equals("invsee") ? t.getInventory() : t.getEnderChest());
      }
      case "heal" -> {
        Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : p;
        if (t == null) {
          Text.error(p, I18n.tr("player.offline", "name", Text.esc(a[1])));
          return;
        }
        Menus.heal(t);
        Text.ok(p, I18n.tr("player.healed", "name", Text.esc(t.getName())));
      }
      case "head", "kopf" -> {
        if (a.length < 2) {
          menus.heads(p);
          return;
        }
        menus.headCommand(p, String.join("", java.util.Arrays.copyOfRange(a, 1, a.length)));
      }
      case "enchant", "verzaubern" -> {
        if (a.length < 3) {
          menus.enchant(p, 0);
          return;
        }
        CustomEnchant ce = customEnchants.get(a[1].toLowerCase(Locale.ROOT));
        if (ce != null) {
          menus.applyCustom(p, ce, a[2], -1);
          return;
        }
        Enchantment e = Enchanting.byKey(a[1]);
        if (e == null) {
          Text.error(p, I18n.tr("enchant.unknown", "name", Text.esc(a[1])));
          return;
        }
        menus.applyVanilla(p, e, a[2], -1);
      }
      default -> p.sendRichMessage(I18n.tr("cmd.help"));
    }
  }

  @Override
  public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] a) {
    List<String> out = new ArrayList<>();
    if (a.length == 1) {
      out.addAll(List.of("rules", "players", "heads", "enchant", "rule", "invsee", "endersee", "heal", "head", "help"));
    } else if (a.length == 2 && List.of("invsee", "endersee", "heal", "head").contains(a[0].toLowerCase(Locale.ROOT))) {
      Bukkit.getOnlinePlayers().forEach(pl -> out.add(pl.getName()));
    } else if (a.length == 2 && a[0].equalsIgnoreCase("rule")) {
      GameRuleTable.RULES.forEach(r -> out.add(r.id()));
    } else if (a.length == 3 && a[0].equalsIgnoreCase("rule")) {
      out.addAll(List.of("true", "false"));
    } else if (a.length == 2 && a[0].equalsIgnoreCase("enchant")) {
      Enchanting.all().forEach(e -> out.add(e.getKey().getKey()));
      customEnchants.all().forEach(e -> out.add(e.id()));
    } else if (a.length == 3 && a[0].equalsIgnoreCase("enchant")) {
      out.addAll(List.of("1", "5", "10", "255"));
    }
    String last = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
    out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(last));
    return out;
  }
}
