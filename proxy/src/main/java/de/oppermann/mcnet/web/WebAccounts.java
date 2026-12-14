package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Dashboard-Konten. Jedes Konto gehört zu einem Minecraft-Namen und entsteht nur über einen
 * Code, den ein Admin im Spiel mit /mc web bekommt. Passwörter: PBKDF2-SHA256 mit Salt.
 */
public final class WebAccounts {

  static final int ITERATIONS = 210_000;
  static final long CODE_TTL_MS = 10 * 60_000L;
  static final long SESSION_TTL_MS = 7L * 24 * 3600_000L;
  private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  private static final SecureRandom RANDOM = new SecureRandom();

  record Account(String name, String salt, String hash, int iterations, long created) {
  }

  record Session(String name, long expires) {
  }

  private final Path file;
  private final Map<String, Account> accounts = new ConcurrentHashMap<>();
  /** Code → (Minecraft-Name, gültig bis). */
  private final Map<String, Map.Entry<String, Long>> codes = new ConcurrentHashMap<>();
  /** SHA-256(Token) → Sitzung (der Token selbst liegt nur im Cookie). */
  private final Map<String, Session> sessions = new ConcurrentHashMap<>();
  /** Fehlversuche pro Schlüssel (IP oder Name): [Anzahl, Fensterbeginn]. */
  private final Map<String, long[]> failures = new ConcurrentHashMap<>();
  /** Gewählte Dashboard-Sprache pro Konto (fehlt = Browsersprache). */
  private final Map<String, String> languages = new ConcurrentHashMap<>();

  public WebAccounts(Path file) {
    this.file = file;
    load();
  }

  private void load() {
    if (file == null || !Files.exists(file)) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
      for (Object o : Json.arr(root.get("accounts"))) {
        Map<String, Object> m = Json.obj(o);
        Object it = m.get("iterations");
        Object cr = m.get("created");
        Account a = new Account(Json.str(m, "name"), Json.str(m, "salt"), Json.str(m, "hash"),
            it instanceof Number n ? n.intValue() : ITERATIONS, cr instanceof Number n ? n.longValue() : 0);
        if (a.name() != null && a.salt() != null && a.hash() != null) {
          accounts.put(key(a.name()), a);
        }
      }
      Json.obj(root.get("languages")).forEach((k, v) -> languages.put(k, String.valueOf(v)));
    } catch (IOException | RuntimeException e) {
      throw new IllegalStateException(I18n.tr("webaccounts.web_accounts_json_nicht_lesbar", "message", e.getMessage()), e);
    }
  }

  private synchronized void save() {
    if (file == null) {
      return;
    }
    List<Object> list = new ArrayList<>();
    for (Account a : accounts.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", a.name());
      m.put("salt", a.salt());
      m.put("hash", a.hash());
      m.put("iterations", a.iterations());
      m.put("created", a.created());
      list.add(m);
    }
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Map<String, Object> root = new LinkedHashMap<>();
      root.put("accounts", list);
      if (!languages.isEmpty()) {
        root.put("languages", new java.util.TreeMap<>(languages));
      }
      Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      throw new UserException(I18n.tr("webaccounts.konten_konnten_nicht_gespeichert_werden", "message", e.getMessage()));
    }
  }

  /** Dashboard-Sprache dieses Kontos, null = automatisch (Browser). */
  public String language(String name) {
    return name == null ? null : languages.get(key(name));
  }

  public void setLanguage(String name, String lang) {
    if (lang == null) {
      languages.remove(key(name));
    } else {
      languages.put(key(name), lang);
    }
    save();
  }

  static String key(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  // ---------------------------------------------------------------- Registrierung

  /** Neuer Code für diesen Minecraft-Namen (ersetzt einen älteren Code desselben Spielers). */
  public String createCode(String mcName) {
    long now = System.currentTimeMillis();
    codes.values().removeIf(e -> e.getValue() < now || key(e.getKey()).equals(key(mcName)));
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 8; i++) {
      if (i == 4) {
        sb.append('-');
      }
      sb.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
    }
    String code = sb.toString();
    codes.put(code, Map.entry(mcName, now + CODE_TTL_MS));
    return code;
  }

  /** Legt das Konto an (oder setzt das Passwort neu) und liefert den Minecraft-Namen. */
  public String register(String code, String password) {
    String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    if (c.length() == 8 && !c.contains("-")) {
      c = c.substring(0, 4) + "-" + c.substring(4);
    }
    Map.Entry<String, Long> e = codes.remove(c);
    if (e == null || e.getValue() < System.currentTimeMillis()) {
      throw new UserException(I18n.tr("webaccounts.code_ungueltig_oder_abgelaufen_im"));
    }
    checkPassword(password);
    String salt = b64(randomBytes(16));
    accounts.put(key(e.getKey()), new Account(e.getKey(), salt, hash(password, salt, ITERATIONS),
        ITERATIONS, System.currentTimeMillis()));
    save();
    // altes Passwort → alte Sitzungen ungültig
    sessions.values().removeIf(s -> key(s.name()).equals(key(e.getKey())));
    return e.getKey();
  }

  static void checkPassword(String password) {
    if (password == null || password.length() < 8) {
      throw new UserException(I18n.tr("webaccounts.passwort_mindestens_8_zeichen"));
    }
    if (password.length() > 200) {
      throw new UserException(I18n.tr("webaccounts.passwort_zu_lang"));
    }
  }

  public boolean remove(String name) {
    boolean had = accounts.remove(key(name)) != null;
    sessions.values().removeIf(s -> key(s.name()).equals(key(name)));
    if (had) {
      save();
    }
    return had;
  }

  public List<String> names() {
    return accounts.values().stream().map(Account::name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
  }

  // ---------------------------------------------------------------- Anmeldung

  /** Prüft Name + Passwort (mit Bremse gegen Durchprobieren) und liefert einen Sitzungs-Token. */
  public String login(String name, String password, String ip) {
    String n = name == null ? "" : name.trim();
    throttle("ip:" + ip);
    throttle("name:" + key(n));
    Account a = accounts.get(key(n));
    boolean ok = a != null && password != null
        && MessageDigest.isEqual(a.hash().getBytes(StandardCharsets.US_ASCII),
            hash(password, a.salt(), a.iterations()).getBytes(StandardCharsets.US_ASCII));
    if (a == null && password != null) {
      hash(password, "AAAAAAAAAAAAAAAAAAAAAA==", ITERATIONS); // gleiche Laufzeit wie bei echtem Konto
    }
    if (!ok) {
      fail("ip:" + ip);
      fail("name:" + key(n));
      throw new UserException(I18n.tr("webaccounts.name_oder_passwort_falsch"));
    }
    failures.remove("name:" + key(n));
    return newSession(a.name());
  }

  String newSession(String name) {
    String token = b64url(randomBytes(32));
    sessions.put(sha(token), new Session(name, System.currentTimeMillis() + SESSION_TTL_MS));
    return token;
  }

  /** Minecraft-Name zur Sitzung oder null. */
  public String session(String token) {
    if (token == null || token.isEmpty()) {
      return null;
    }
    String k = sha(token);
    Session s = sessions.get(k);
    if (s == null) {
      return null;
    }
    if (s.expires() < System.currentTimeMillis() || !accounts.containsKey(key(s.name()))) {
      sessions.remove(k);
      return null;
    }
    return s.name();
  }

  void logout(String token) {
    if (token != null) {
      sessions.remove(sha(token));
    }
  }

  private void throttle(String k) {
    long[] f = failures.get(k);
    if (f != null && System.currentTimeMillis() - f[1] < 10 * 60_000L && f[0] >= 10) {
      throw new UserException(I18n.tr("webaccounts.zu_viele_fehlversuche_bitte_10"));
    }
  }

  private void fail(String k) {
    long now = System.currentTimeMillis();
    failures.compute(k, (kk, f) -> f == null || now - f[1] >= 10 * 60_000L
        ? new long[] {1, now} : new long[] {f[0] + 1, f[1]});
  }

  // ---------------------------------------------------------------- Krypto

  static String hash(String password, String salt, int iterations) {
    try {
      PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), Base64.getDecoder().decode(salt),
          iterations, 256);
      byte[] h = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      spec.clearPassword();
      return b64(h);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static String sha(String s) {
    try {
      return b64(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] randomBytes(int n) {
    byte[] b = new byte[n];
    RANDOM.nextBytes(b);
    return b;
  }

  private static String b64(byte[] b) {
    return Base64.getEncoder().encodeToString(b);
  }

  private static String b64url(byte[] b) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }
}
