package de.oppermann.mcnet.economy;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * mcnet-economy: Geld pro Server. Nachfolger von SimpleEconomy (Famoushistory &amp; PixHD) – statt
 * Config/MySQL eine Datei je Server, Beträge in Cent, Vault-Anbindung über VaultUnlocked.
 * Einstellungen in config.json: Währung, Startguthaben.
 */
public final class EconomyPlugin extends JavaPlugin implements Listener, TabExecutor {

  private static final String PREFIX = "<dark_gray>[<gold>$</gold>]</dark_gray> "; // i18n-ignore (Symbol)

  private Ledger ledger;
  private Money money;
  private long startCents;
  private volatile boolean changed;

  @Override
  public void onEnable() {
    I18n.reload(getClass().getClassLoader());
    Path dir = getDataFolder().toPath();
    loadConfig(dir.resolve("config.json"));
    ledger = new Ledger(dir.resolve("balances.json"));
    try {
      ledger.load();
    } catch (IOException | RuntimeException e) {
      getLogger().severe("balances.json unlesbar – Plugin bleibt aus, damit nichts überschrieben wird: " + e);
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    getServer().getPluginManager().registerEvents(this, this);
    for (String c : List.of("money", "pay", "baltop", "eco")) {
      PluginCommand cmd = getCommand(c);
      if (cmd != null) {
        cmd.setExecutor(this);
        cmd.setTabCompleter(this);
      }
    }
    Bukkit.getOnlinePlayers().forEach(p -> open(p.getUniqueId(), p.getName()));
    // alle 30 s speichern, wenn sich etwas geändert hat
    Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::saveQuietly, 600, 600);
    getLogger().info(VaultBridge.register(this) ? "Bei Vault angemeldet." : "Kein Vault/VaultUnlocked – nur eigene Befehle.");
  }

  @Override
  public void onDisable() {
    markChanged();
    saveQuietly();
  }

  private void loadConfig(Path file) {
    Map<String, Object> c = new LinkedHashMap<>();
    c.put("currencySymbol", "$");
    c.put("currencySingular", "Dollar");
    c.put("currencyPlural", "Dollar");
    c.put("startBalance", 0);
    try {
      if (Files.exists(file)) {
        c.putAll(Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8))));
      } else {
        Files.createDirectories(file.getParent());
        Files.writeString(file, Json.write(c), StandardCharsets.UTF_8);
      }
    } catch (IOException | RuntimeException e) {
      getLogger().warning("config.json unlesbar, nehme Standardwerte: " + e);
    }
    money = new Money(String.valueOf(c.get("currencySymbol")), String.valueOf(c.get("currencySingular")),
        String.valueOf(c.get("currencyPlural")));
    Long start = Money.parse(String.valueOf(c.get("startBalance")));
    startCents = start == null ? 0 : start;
  }

  Ledger ledger() {
    return ledger;
  }

  Money money() {
    return money;
  }

  void open(UUID id, String name) {
    ledger.open(id, name, startCents);
    markChanged();
  }

  void markChanged() {
    changed = true;
  }

  private void saveQuietly() {
    if (!changed || ledger == null) {
      return;
    }
    changed = false;
    try {
      ledger.save();
    } catch (IOException e) {
      changed = true;
      getLogger().warning("balances.json nicht gespeichert: " + e.getMessage());
    }
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent e) {
    open(e.getPlayer().getUniqueId(), e.getPlayer().getName());
  }

  // ---------------------------------------------------------------- Befehle

  private String fmt(long cents) {
    return money.format(cents, I18n.locale());
  }

  private void say(CommandSender to, String text) {
    to.sendRichMessage(PREFIX + text);
  }

  @Override
  public boolean onCommand(CommandSender sender, Command command, String label, String[] a) {
    Lang.run(sender, () -> {
      switch (command.getName()) {
        case "money" -> money(sender, a);
        case "pay" -> pay(sender, a);
        case "baltop" -> baltop(sender);
        case "eco" -> eco(sender, a);
        default -> {
          // nur unsere Befehle
        }
      }
    });
    return true;
  }

  private void money(CommandSender s, String[] a) {
    if (a.length == 0) {
      if (s instanceof Player p) {
        say(s, I18n.tr("money.own", "amount", fmt(ledger.balance(p.getUniqueId()))));
      } else {
        say(s, I18n.tr("usage", "usage", "/money <spieler>"));
      }
      return;
    }
    Ledger.Account acc = find(a[0]);
    if (acc == null) {
      say(s, I18n.tr("unknown_player", "name", esc(a[0])));
      return;
    }
    say(s, I18n.tr("money.other", "name", esc(acc.name()), "amount", fmt(acc.cents())));
  }

  private void pay(CommandSender s, String[] a) {
    if (!(s instanceof Player p)) {
      say(s, I18n.tr("players_only"));
      return;
    }
    if (a.length < 2) {
      say(s, I18n.tr("usage", "usage", I18n.tr("pay.usage")));
      return;
    }
    Long cents = Money.parse(a[1]);
    if (cents == null || cents <= 0) {
      say(s, I18n.tr("bad_amount", "value", esc(a[1])));
      return;
    }
    Ledger.Account to = find(a[0]);
    if (to == null) {
      say(s, I18n.tr("unknown_player", "name", esc(a[0])));
      return;
    }
    if (to.id().equals(p.getUniqueId())) {
      say(s, I18n.tr("pay.self"));
      return;
    }
    if (!ledger.transfer(p.getUniqueId(), to.id(), to.name(), cents)) {
      say(s, I18n.tr("pay.not_enough", "amount", fmt(ledger.balance(p.getUniqueId()))));
      return;
    }
    markChanged();
    say(s, I18n.tr("pay.sent", "amount", fmt(cents), "name", esc(to.name())));
    Player target = Bukkit.getPlayer(to.id());
    if (target != null) {
      Lang.run(target, () -> say(target, I18n.tr("pay.received", "amount", fmt(cents), "name", esc(p.getName()))));
    }
  }

  private void baltop(CommandSender s) {
    StringBuilder sb = new StringBuilder(I18n.tr("baltop.header"));
    int i = 1;
    for (Ledger.Account acc : ledger.top(10)) {
      sb.append('\n').append(I18n.tr("baltop.line", "rank", i++, "name", esc(acc.name()), "amount", fmt(acc.cents())));
    }
    if (i == 1) {
      sb.append('\n').append(I18n.tr("baltop.empty"));
    }
    s.sendRichMessage(sb.toString());
  }

  private void eco(CommandSender s, String[] a) {
    String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
    if (!List.of("give", "take", "set", "reset").contains(sub) || a.length < (sub.equals("reset") ? 2 : 3)) {
      s.sendRichMessage(I18n.tr("eco.help"));
      return;
    }
    Ledger.Account acc = find(a[1]);
    if (acc == null) {
      say(s, I18n.tr("unknown_player", "name", esc(a[1])));
      return;
    }
    long cents = 0;
    if (!sub.equals("reset")) {
      Long c = Money.parse(a[2]);
      if (c == null) {
        say(s, I18n.tr("bad_amount", "value", esc(a[2])));
        return;
      }
      cents = c;
    }
    switch (sub) {
      case "give" -> ledger.add(acc.id(), acc.name(), cents);
      case "take" -> ledger.set(acc.id(), acc.name(), Math.max(0, ledger.balance(acc.id()) - cents));
      case "set" -> ledger.set(acc.id(), acc.name(), cents);
      default -> ledger.set(acc.id(), acc.name(), startCents);
    }
    markChanged();
    getLogger().info(s.getName() + ": eco " + sub + " " + acc.name() + " " + (a.length > 2 ? a[2] : "")
        + " → " + Money.toDouble(ledger.balance(acc.id())));
    say(s, I18n.tr("eco.done", "name", esc(acc.name()), "amount", fmt(ledger.balance(acc.id()))));
  }

  /** Konto per Name: bekannt, online oder schon einmal auf dem Server gewesen. */
  private Ledger.Account find(String name) {
    Ledger.Account acc = ledger.byName(name);
    if (acc != null) {
      return acc;
    }
    OfflinePlayer op = Bukkit.getPlayerExact(name);
    if (op == null) {
      op = Bukkit.getOfflinePlayerIfCached(name);
    }
    if (op == null) {
      return null;
    }
    open(op.getUniqueId(), op.getName() != null ? op.getName() : name);
    return ledger.get(op.getUniqueId());
  }

  private static String esc(String s) {
    return s == null ? "" : s.replace("\\", "\\\\").replace("<", "\\<");
  }

  @Override
  public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] a) {
    List<String> out = new ArrayList<>();
    String cmd = command.getName();
    if (cmd.equals("eco") && a.length == 1) {
      out.addAll(List.of("give", "take", "set", "reset"));
    } else if ((cmd.equals("money") || cmd.equals("pay")) && a.length == 1
        || cmd.equals("eco") && a.length == 2) {
      Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
    } else if (cmd.equals("pay") && a.length == 2 || cmd.equals("eco") && a.length == 3) {
      out.addAll(List.of("10", "100", "1000"));
    }
    String last = a.length == 0 ? "" : a[a.length - 1].toLowerCase(Locale.ROOT);
    out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
    return out;
  }
}
