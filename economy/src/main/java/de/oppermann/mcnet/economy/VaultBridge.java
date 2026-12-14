package de.oppermann.mcnet.economy;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.ServicePriority;

/**
 * Meldet das Geld bei Vault an (Shops, Jobs, Grundstücks-Plugins … sprechen nur Vault). Ohne
 * Abhängigkeit beim Bauen: die Vault-Schnittstelle {@code net.milkbowl.vault.economy.Economy} wird zur
 * Laufzeit geladen und per Proxy erfüllt – VaultUnlocked bietet genau diese Schnittstelle weiter an.
 */
final class VaultBridge implements InvocationHandler {

  private static final String ECONOMY = "net.milkbowl.vault.economy.Economy";
  private static final String RESPONSE = "net.milkbowl.vault.economy.EconomyResponse";

  private final EconomyPlugin plugin;
  private Constructor<?> responseCtor;
  private Object success;
  private Object failure;
  private Object notImplemented;

  private VaultBridge(EconomyPlugin plugin) {
    this.plugin = plugin;
  }

  /** Bei Vault anmelden; false = kein Vault/VaultUnlocked auf dem Server. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  static boolean register(EconomyPlugin plugin) {
    ClassLoader cl = plugin.getClass().getClassLoader();
    Class<?> economy;
    try {
      economy = Class.forName(ECONOMY, true, cl);
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
    VaultBridge bridge = new VaultBridge(plugin);
    try {
      Class<?> response = Class.forName(RESPONSE, true, cl);
      Class<?> type = Class.forName(RESPONSE + "$ResponseType", true, cl);
      bridge.responseCtor = response.getConstructor(double.class, double.class, type, String.class);
      for (Object c : type.getEnumConstants()) {
        switch (((Enum<?>) c).name()) {
          case "SUCCESS" -> bridge.success = c;
          case "FAILURE" -> bridge.failure = c;
          case "NOT_IMPLEMENTED" -> bridge.notImplemented = c;
          default -> {
            // weitere Werte sind uns egal
          }
        }
      }
    } catch (ReflectiveOperationException e) {
      plugin.getLogger().warning("Vault-Schnittstelle unbekannt: " + e);
      return false;
    }
    Object proxy = Proxy.newProxyInstance(economy.getClassLoader(), new Class<?>[] {economy}, bridge);
    Bukkit.getServicesManager().register((Class) economy, proxy, plugin, ServicePriority.Normal);
    return true;
  }

  @Override
  public Object invoke(Object proxy, Method m, Object[] a) throws ReflectiveOperationException {
    Object[] args = a == null ? new Object[0] : a;
    String n = m.getName();
    Ledger ledger = plugin.ledger();
    return switch (n) {
      case "isEnabled" -> plugin.isEnabled();
      case "getName" -> "mcnet-economy";
      case "hasBankSupport" -> false;
      case "fractionalDigits" -> 2;
      case "format" -> plugin.money().format(Money.fromDouble((Double) args[0]), de.oppermann.mcnet.common.I18n.locale());
      case "currencyNamePlural" -> plugin.money().plural();
      case "currencyNameSingular" -> plugin.money().singular();
      case "hasAccount" -> account(args[0]) != null && ledger.has(account(args[0]));
      case "createPlayerAccount" -> {
        UUID id = account(args[0]);
        if (id != null) {
          plugin.open(id, name(args[0]));
        }
        yield id != null;
      }
      case "getBalance" -> {
        UUID id = account(args[0]);
        yield id == null ? 0.0 : Money.toDouble(ledger.balance(id));
      }
      case "has" -> {
        UUID id = account(args[0]);
        yield id != null && ledger.balance(id) >= Money.fromDouble((Double) args[args.length - 1]);
      }
      case "withdrawPlayer", "depositPlayer" -> change(args, n.equals("depositPlayer"));
      case "getBanks" -> List.of();
      case "toString" -> "mcnet-economy (Vault)";
      case "hashCode" -> System.identityHashCode(proxy);
      case "equals" -> proxy == args[0];
      default -> m.getReturnType() == boolean.class ? false : response(0, 0, notImplemented, "Banken gibt es nicht");
    };
  }

  private Object change(Object[] args, boolean deposit) throws ReflectiveOperationException {
    UUID id = account(args[0]);
    double amount = (Double) args[args.length - 1];
    if (id == null) {
      return response(amount, 0, failure, "Unbekanntes Konto");
    }
    if (amount < 0) {
      return response(amount, Money.toDouble(plugin.ledger().balance(id)), failure, "Negativer Betrag");
    }
    plugin.open(id, name(args[0]));
    long cents = Money.fromDouble(amount);
    boolean ok = plugin.ledger().add(id, name(args[0]), deposit ? cents : -cents);
    plugin.markChanged();
    double bal = Money.toDouble(plugin.ledger().balance(id));
    return ok ? response(amount, bal, success, null) : response(amount, bal, failure, "Nicht genug Geld");
  }

  private Object response(double amount, double balance, Object type, String error) throws ReflectiveOperationException {
    return responseCtor.newInstance(amount, balance, type, error);
  }

  /** Spieler (OfflinePlayer) oder Name → UUID. */
  private UUID account(Object who) {
    if (who instanceof OfflinePlayer op) {
      return op.getUniqueId();
    }
    if (who instanceof String s) {
      Ledger.Account a = plugin.ledger().byName(s);
      if (a != null) {
        return a.id();
      }
      OfflinePlayer op = Bukkit.getPlayerExact(s);
      if (op == null) {
        op = Bukkit.getOfflinePlayerIfCached(s);
      }
      return op == null ? null : op.getUniqueId();
    }
    return null;
  }

  private static String name(Object who) {
    if (who instanceof OfflinePlayer op) {
      return op.getName();
    }
    return who instanceof String s ? s : null;
  }
}
