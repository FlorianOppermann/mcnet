package de.oppermann.mcnet.economy;

import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Kontostände dieses Servers in Cent (keine Rundungsfehler), gespeichert in balances.json. Alle Methoden
 * sind threadsicher; Vault-Plugins rufen teils aus anderen Threads.
 */
public final class Ledger {

  /** Ein Konto. */
  public record Account(UUID id, String name, long cents) {
  }

  private final Path file;
  private final Map<UUID, Account> accounts = new ConcurrentHashMap<>();
  private volatile boolean dirty;

  public Ledger(Path file) {
    this.file = file;
  }

  public synchronized void load() throws IOException {
    accounts.clear();
    if (!Files.exists(file)) {
      return;
    }
    Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
    for (Object o : Json.arr(root.get("accounts"))) {
      Map<String, Object> m = Json.obj(o);
      try {
        UUID id = UUID.fromString(String.valueOf(m.get("uuid")));
        long cents = m.get("cents") instanceof Number n ? n.longValue() : 0;
        accounts.put(id, new Account(id, String.valueOf(m.get("name")), cents));
      } catch (IllegalArgumentException ignored) {
        // kaputter Eintrag
      }
    }
  }

  /** Speichert, wenn sich etwas geändert hat (atomar über eine Zwischendatei). */
  public synchronized void save() throws IOException {
    if (!dirty) {
      return;
    }
    List<Object> list = new ArrayList<>();
    for (Account a : accounts.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("uuid", a.id().toString());
      m.put("name", a.name());
      m.put("cents", a.cents());
      list.add(m);
    }
    Files.createDirectories(file.getParent());
    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    Files.writeString(tmp, Json.write(Map.of("accounts", list)), StandardCharsets.UTF_8);
    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    dirty = false;
  }

  public boolean has(UUID id) {
    return accounts.containsKey(id);
  }

  public Account get(UUID id) {
    return accounts.get(id);
  }

  /** Konto per Name (ohne Groß-/Kleinschreibung), null = unbekannt. */
  public Account byName(String name) {
    if (name == null) {
      return null;
    }
    String n = name.toLowerCase(Locale.ROOT);
    for (Account a : accounts.values()) {
      if (a.name().toLowerCase(Locale.ROOT).equals(n)) {
        return a;
      }
    }
    return null;
  }

  /** Legt das Konto mit Startguthaben an, falls es fehlt; aktualisiert den Namen. */
  public synchronized Account open(UUID id, String name, long startCents) {
    Account a = accounts.get(id);
    if (a == null) {
      a = new Account(id, name, Math.max(0, startCents));
    } else if (name != null && !name.equals(a.name())) {
      a = new Account(id, name, a.cents());
    } else {
      return a;
    }
    accounts.put(id, a);
    dirty = true;
    return a;
  }

  public long balance(UUID id) {
    Account a = accounts.get(id);
    return a == null ? 0 : a.cents();
  }

  public synchronized void set(UUID id, String name, long cents) {
    Account a = accounts.get(id);
    accounts.put(id, new Account(id, a != null ? a.name() : name, Math.max(0, cents)));
    dirty = true;
  }

  /** Einzahlen (delta &gt; 0) oder abheben (delta &lt; 0); false = nicht genug Geld, nichts geändert. */
  public synchronized boolean add(UUID id, String name, long delta) {
    long now = balance(id);
    long next = Math.addExact(now, delta);
    if (next < 0) {
      return false;
    }
    set(id, name, next);
    return true;
  }

  /** Überweisung; false = nicht genug Geld. */
  public synchronized boolean transfer(UUID from, UUID to, String toName, long cents) {
    if (cents <= 0 || balance(from) < cents) {
      return false;
    }
    add(from, null, -cents);
    add(to, toName, cents);
    return true;
  }

  public List<Account> top(int n) {
    List<Account> l = new ArrayList<>(accounts.values());
    l.sort(Comparator.comparingLong(Account::cents).reversed().thenComparing(Account::name));
    return l.subList(0, Math.min(n, l.size()));
  }
}
