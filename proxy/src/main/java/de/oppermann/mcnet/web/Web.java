package de.oppermann.mcnet.web;

import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;

/**
 * Web-Dashboard: kleiner eigener HTTP-Server (nur java.base), gedacht hinter
 * "tailscale serve" (HTTPS, nur im eigenen Tailnet). Alle Rechte prüft Velocity.
 */
public final class Web {
  private final CommandApi commandApi = new CommandApi(this);

  private final ContentApi contentApi = new ContentApi(this);

  final ServerApi serverApi = new ServerApi(this);

  static final long MAX_UPLOAD = 4L << 30; // 4 GB (Welten)
  static final int MAX_TEXT = 2 << 20;     // Editor: Dateien bis 2 MB
  static final int MAX_DOWNLOAD = 64 << 20; // Velocity hat wenig RAM
  private static final String COOKIE = "mcnet_session";

  private final int port;
  private final WebAccounts accounts;
  final ServerManager mgr;
  private final McCommand mc;
  final LobbyBridge bridge;
  private volatile ModerationService tools;
  /** true: nur die öffentliche Live-Karte, kein Dashboard. */
  private final boolean publicMap;
  volatile LiveMap map;

  public void setMap(LiveMap m) {
    this.map = m;
  }

  /** Öffentlicher Server nur für die Live-Karte (ohne Login, nur lesen). */
  public static Web publicMap(int port, LiveMap map, Logger log) {
    Web w = new Web(port, null, null, null, null, log, true);
    w.map = map;
    return w;
  }

  volatile ModpackCreator modpacks;

  public void setModpacks(ModpackCreator m) {
    this.modpacks = m;
  }

  volatile GameStats gameStats;

  public void setGameStats(GameStats g) {
    this.gameStats = g;
  }

  public void setTools(ModerationService t) {
    this.tools = t;
  }

  /** Protokoll-Eintrag für eine Dashboard-Aktion. */
  void rec(String user, String action, String target, String detail) {
    ModerationService t = tools;
    if (t != null) {
      t.audit.record(user, AuditLog.WEB, action, target, detail);
    }
  }
  final Logger log;
  private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  private volatile ServerSocket socket;
  /** Nachrichten pro Admin (Rückmeldungen von /mc-Befehlen, auch zeitversetzte). */
  final Map<String, Deque<Object[]>> feeds = new ConcurrentHashMap<>();
  final java.util.concurrent.atomic.AtomicLong seq = new java.util.concurrent.atomic.AtomicLong();

  private volatile PerformanceMonitor monitor;

  private static final Map<String, String> STATIC = Map.of(
      "/", "index.html", "/index.html", "index.html", "/app.js", "app.js", "/style.css", "style.css");

  public Web(int port, WebAccounts accounts, ServerManager mgr, McCommand mc, LobbyBridge bridge, Logger log) {
    this(port, accounts, mgr, mc, bridge, log, false);
  }

  private Web(int port, WebAccounts accounts, ServerManager mgr, McCommand mc, LobbyBridge bridge, Logger log,
      boolean publicMap) {
    this.publicMap = publicMap;
    this.port = port;
    this.accounts = accounts;
    this.mgr = mgr;
    this.mc = mc;
    this.bridge = bridge;
    this.log = log;
  }

  public void start() throws IOException {
    ServerSocket ss = new ServerSocket(port, 50, InetAddress.getByName("0.0.0.0"));
    socket = ss;
    Thread t = new Thread(() -> {
      while (!ss.isClosed()) {
        try {
          Socket c = ss.accept();
          pool.execute(() -> handle(c));
        } catch (IOException e) {
          if (!ss.isClosed()) {
            log.warn("Dashboard: " + e.getMessage());
          }
        }
      }
    }, "mcnet-web");
    t.setDaemon(true);
    t.start();
  }

  public void stop() {
    try {
      ServerSocket ss = socket;
      if (ss != null) {
        ss.close();
      }
    } catch (IOException ignored) {
      // egal
    }
    pool.shutdownNow();
  }

  // ================================================================ HTTP

  private void handle(Socket c) {
    try (c) {
      c.setSoTimeout(60_000);
      InputStream in = new java.io.BufferedInputStream(c.getInputStream());
      WebRequest req = HttpCodec.parse(in);
      if (req == null) {
        return;
      }
      req.remote = c.getInetAddress() == null ? null : c.getInetAddress().getHostAddress();
      WebResponse res;
      try {
        res = routeInLanguage(req);
      } catch (UserException e) {
        res = WebResponse.error(400, e.getMessage());
      } catch (RuntimeException e) {
        Throwable u = Msg.unwrap(e);
        if (u instanceof UserException ue) {
          res = WebResponse.error(400, ue.getMessage());
        } else {
          log.warn("Dashboard-Fehler bei " + req.method + " " + req.path, e);
          res = WebResponse.error(500, I18n.tr("web.interner_fehler", "message", e.getMessage()));
        }
      }
      HttpCodec.write(c.getOutputStream(), res);
    } catch (IOException e) {
      // Verbindung abgebrochen
    }
  }

  // ================================================================ Sprache

  /** Sprache einer Anfrage: ?lang=, sonst gewählte Sprache des Dashboard-Kontos, sonst Browser, sonst Standard. */
  String requestLanguage(WebRequest req) {
    String q = I18n.normalize(req.q("lang"));
    if (q != null) {
      return q;
    }
    if (!publicMap && accounts != null) {
      String chosen = I18n.normalize(accounts.language(accounts.session(req.cookie(COOKIE))));
      if (chosen != null) {
        return chosen;
      }
    }
    return browserLanguage(req.header("accept-language"));
  }

  /** "en-US,en;q=0.9,de;q=0.8" → erste vorhandene Sprache. */
  static String browserLanguage(String acceptLanguage) {
    if (acceptLanguage != null) {
      for (String part : acceptLanguage.split(",")) {
        String l = I18n.normalize(part.split(";")[0].trim());
        if (l != null) {
          return l;
        }
      }
    }
    return I18n.defaultLanguage();
  }

  private WebResponse routeInLanguage(WebRequest req) throws IOException {
    IOException[] failed = new IOException[1];
    WebResponse res = I18n.with(requestLanguage(req), () -> {
      try {
        return route(req);
      } catch (IOException e) {
        failed[0] = e;
        return null;
      }
    });
    if (failed[0] != null) {
      throw failed[0];
    }
    return res;
  }

  /** Sprachwahl im Dashboard (GET: Stand, POST {lang}: speichern; null = automatisch). */
  private WebResponse languageApi(WebRequest req, String user) throws IOException {
    if (req.method.equals("POST")) {
      String l = Json.str(req.json(), "lang");
      accounts.setLanguage(user, l == null || l.isBlank() ? null : I18n.normalize(l));
    }
    String chosen = accounts.language(user);
    return WebResponse.json(Map.of("lang", I18n.with(requestLanguage(req), I18n::lang), "chosen",
        chosen == null ? "" : chosen, "languages", List.copyOf(I18n.languages()), "network", I18n.defaultLanguage()));
  }

  /** Texte fürs Dashboard bzw. die öffentlichen Seiten (Präfix dash./pub.). */
  WebResponse textsApi(WebRequest req, String prefix) {
    WebResponse r = WebResponse.json(Map.of("lang", I18n.lang(), "texts", I18n.all(I18n.lang(), prefix)));
    r.headers.put("Cache-Control", "no-cache");
    return r;
  }

  /**
   * Dieselben Texte als Skript ({@code <script src="/i18n.js">} vor dem eigentlichen Skript), damit sie
   * schon beim Laden da sind. {@code ?set=pub} für die öffentlichen Seiten (Karte, Statistik).
   */
  WebResponse textsScript(WebRequest req) {
    String prefix = "pub".equals(req.query.get("set")) ? "pub." : "dash.";
    WebResponse r = new WebResponse();
    r.type = "application/javascript; charset=utf-8";
    r.body = ("window.MCNET_I18N = " + Json.write(Map.of("lang", I18n.lang(), "texts", I18n.all(I18n.lang(), prefix)))
        + ";\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    r.headers.put("Cache-Control", "no-cache");
    return r;
  }

  // ================================================================ Routen

  WebResponse route(WebRequest req) throws IOException {
    String p = req.path;
    LiveMap m = map;
    if (publicMap) {
      if (p.equals("/") && req.method.equals("GET")) {
        WebResponse r = new WebResponse();
        r.status = 302;
        r.headers.put("Location", "/map/");
        return r;
      }
      if (p.equals("/api/i18n") && req.method.equals("GET")) {
        return textsApi(req, "pub.");
      }
      if (p.equals("/i18n.js") && req.method.equals("GET")) {
        return textsScript(req);
      }
      ModpackCreator mp = modpacks;
      if (mp != null && p.startsWith("/pack/") && req.method.equals("GET")) {
        return mp.export().serve(p);
      }
      GameStats gs = gameStats;
      if (gs != null && (p.equals("/stats") || p.startsWith("/stats/")) && req.method.equals("GET")) {
        return gs.web().servePublic(p, req.query);
      }
      return m != null && (p.equals("/map") || p.startsWith("/map/")) ? m.handle(req, true)
          : WebResponse.error(404, I18n.tr("web.nicht_gefunden"));
    }
    if (m != null && (p.equals("/map") || p.startsWith("/map/"))) {
      return m.handle(req, false);
    }
    if (req.method.equals("GET") && p.equals("/i18n.js")) {
      return textsScript(req);
    }
    if (req.method.equals("GET") && !p.startsWith("/api/")) {
      return staticFile(p);
    }
    if (!p.startsWith("/api/")) {
      return WebResponse.error(404, I18n.tr("web.nicht_gefunden"));
    }
    // Schutz vor Cross-Site-Anfragen: eigener Header, den fremde Seiten nicht setzen dürfen
    if (!req.method.equals("GET") && !"1".equals(req.header("x-mcnet"))) {
      return WebResponse.error(403, I18n.tr("web.missing_header"));
    }
    switch (p) {
      case "/api/i18n" -> {
        return textsApi(req, "dash.");
      }
      case "/api/register" -> {
        Map<String, Object> b = req.json();
        String name = accounts.register(Json.str(b, "code"), Json.str(b, "password"));
        if (!mc.isAdminName(name)) {
          accounts.remove(name);
          return WebResponse.error(403, I18n.tr("web.ist_kein_admin", "name", name));
        }
        log.info("Dashboard-Konto für " + name + " angelegt");
        rec(name, "web register", null, null);
        return withSession(WebResponse.json(Map.of("name", name)), accounts.newSession(name), req);
      }
      case "/api/login" -> {
        Map<String, Object> b = req.json();
        String token = accounts.login(Json.str(b, "name"), Json.str(b, "password"), req.ip());
        String name = accounts.session(token);
        if (!mc.isAdminName(name)) {
          accounts.logout(token);
          return WebResponse.error(403, I18n.tr("web.ist_kein_admin_mehr", "name", name));
        }
        log.info("Dashboard-Anmeldung: " + name + " (" + req.ip() + ")");
        rec(name, "web login", null, req.ip());
        return withSession(WebResponse.json(Map.of("name", name)), token, req);
      }
      case "/api/logout" -> {
        accounts.logout(req.cookie(COOKIE));
        WebResponse r = WebResponse.json(Map.of("ok", true));
        r.headers.put("Set-Cookie", COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
        return r;
      }
      default -> {
        // alles Weitere nur angemeldet und als Admin
      }
    }
    String user = accounts.session(req.cookie(COOKIE));
    if (user == null) {
      return WebResponse.error(401, I18n.tr("web.bitte_anmelden"));
    }
    if (!mc.isAdminName(user)) {
      accounts.logout(req.cookie(COOKIE));
      return WebResponse.error(403, I18n.tr("web.kein_admin_mehr"));
    }
    req.user = user;
    return switch (p) {
      case "/api/me" -> WebResponse.json(Map.of("name", user, "web", true));
      case "/api/lang" -> languageApi(req, user);
      case "/api/action" -> commandApi.action(req);
      case "/api/feed" -> commandApi.feed(req);
      case "/api/logs" -> serverApi.logs(req);
      case "/api/console" -> serverApi.console(req);
      case "/api/files" -> serverApi.files(req);
      case "/api/file" -> serverApi.file(req);
      case "/api/world" -> serverApi.world(req);
      case "/api/rules" -> serverApi.rules(req);
      case "/api/jar" -> serverApi.jarUpload(req);
      case "/api/backups" -> contentApi.backups(req);
      case "/api/packs" -> contentApi.packs(req);
      case "/api/modpack" -> contentApi.modpack(req);
      case "/api/gamestats" -> contentApi.gameStatsApi(req);
      case "/api/nodes" -> nodes();
      case "/api/perf" -> WebResponse.json(monitor().views().overview());
      case "/api/perf/series" -> WebResponse.json(monitor().views().seriesJson(req.q("kind"), req.q("name"), req.q("range")));
      case "/api/perf/config" -> perfConfig(req);
      default -> WebResponse.error(404, "Unbekannt");
    };
  }

  public void setMonitor(PerformanceMonitor m) {
    this.monitor = m;
  }

  private PerformanceMonitor monitor() {
    PerformanceMonitor m = monitor;
    if (m == null) {
      throw new UserException(I18n.tr("web.leistungsueberwachung_ist_aus"));
    }
    return m;
  }

  private WebResponse perfConfig(WebRequest req) throws IOException {
    if (!req.method.equals("POST")) {
      return WebResponse.error(405, I18n.tr("web.nur_post"));
    }
    String summary = monitor().setConfig(req.json());
    rec(req.user, "perf alerts", null, summary);
    return WebResponse.json(monitor().config.toJson());
  }

  private WebResponse withSession(WebResponse r, String token, WebRequest req) {
    String host = req.header("host");
    boolean https = "https".equalsIgnoreCase(req.header("x-forwarded-proto"))
        || (host != null && host.toLowerCase(Locale.ROOT).contains(".ts.net"));
    r.headers.put("Set-Cookie", COOKIE + "=" + token + "; Path=/; Max-Age="
        + WebAccounts.SESSION_TTL_MS / 1000 + "; HttpOnly; SameSite=Strict" + (https ? "; Secure" : ""));
    return r;
  }

  private WebResponse nodes() {
    List<Object> out = new ArrayList<>();
    for (NodeRegistry.Node n : mgr.nodes().all()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", n.name);
      m.put("local", n.local());
      m.put("online", n.online);
      m.put("error", n.lastError == null ? "" : n.lastError);
      int used = 0;
      int count = 0;
      for (ManagedServer s : mgr.all()) {
        if (s.node.equals(n.name)) {
          count++;
          if (s.running) {
            used += (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)) / 1048576);
          }
        }
      }
      m.put("servers", count);
      m.put("usedMb", used);
      m.put("disk", n.diskPercent);
      m.put("proxmox", n.proxmox != null);
      m.put("poweredOff", n.poweredOff);
      if (n.proxmox != null && n.online && n.powerIdleMinutes > 0 && n.idleSince > 0) {
        long left = n.powerIdleMinutes * 60_000L - (System.currentTimeMillis() - n.idleSince);
        m.put("sleepInMin", Math.max(0, left / 60_000));
      }
      if (n.local()) {
        HostStats.Mem hm = HostStats.memory();
        if (hm != null) {
          m.put("freeMb", hm.availableMb());
          m.put("totalMb", hm.totalMb());
        }
      } else {
        m.put("totalMb", n.maxRamMb);
        m.put("address", n.address);
      }
      out.add(m);
    }
    return WebResponse.json(Map.of("nodes", out));
  }

  // ================================================================ statische Dateien

  private WebResponse staticFile(String path) throws IOException {
    String f = STATIC.get(path);
    if (f == null) {
      return WebResponse.error(404, I18n.tr("web.nicht_gefunden"));
    }
    try (InputStream in = Web.class.getResourceAsStream("/web/" + f)) {
      if (in == null) {
        return WebResponse.error(404, I18n.tr("web.nicht_gefunden"));
      }
      WebResponse r = new WebResponse();
      r.body = in.readAllBytes();
      r.type = f.endsWith(".html") ? "text/html; charset=utf-8"
          : f.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8";
      return r;
    }
  }

  ServerApi serverApi() {
    return serverApi;
  }

  ContentApi contentApi() {
    return contentApi;
  }

  CommandApi commandApi() {
    return commandApi;
  }
}
