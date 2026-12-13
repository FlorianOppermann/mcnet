package de.oppermann.mcnet.web;

import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.moderation.ModerationService;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.Tar;
import de.oppermann.mcnet.util.UserException;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;

/**
 * Web-Dashboard: kleiner eigener HTTP-Server (nur java.base), gedacht hinter
 * "tailscale serve" (HTTPS, nur im eigenen Tailnet). Alle Rechte prüft Velocity.
 */
public final class Web {

  static final int MAX_JSON = 1 << 20;
  static final long MAX_UPLOAD = 4L << 30; // 4 GB (Welten)
  static final int MAX_TEXT = 2 << 20;     // Editor: Dateien bis 2 MB
  static final int MAX_DOWNLOAD = 64 << 20; // Velocity hat wenig RAM
  private static final String COOKIE = "mcnet_session";

  private final int port;
  private final WebAccounts accounts;
  private final ServerManager mgr;
  private final McCommand mc;
  private final LobbyBridge bridge;
  private volatile ModerationService tools;
  /** true: nur die öffentliche Live-Karte, kein Dashboard. */
  private final boolean publicMap;
  private volatile LiveMap map;

  public void setMap(LiveMap m) {
    this.map = m;
  }

  /** Öffentlicher Server nur für die Live-Karte (ohne Login, nur lesen). */
  public static Web publicMap(int port, LiveMap map, Logger log) {
    Web w = new Web(port, null, null, null, null, log, true);
    w.map = map;
    return w;
  }

  private volatile ModpackCreator modpacks;

  public void setModpacks(ModpackCreator m) {
    this.modpacks = m;
  }

  private volatile GameStats gameStats;

  public void setGameStats(GameStats g) {
    this.gameStats = g;
  }

  /** Dashboard: GET ?op=meta|top|player (wie die öffentliche Seite), POST {public: bool}. */
  private Response gameStatsApi(Request req) throws IOException {
    GameStats gs = gameStats;
    if (gs == null) {
      return Response.error(503, "Spielerstatistik ist noch nicht bereit.");
    }
    if (req.method.equals("POST")) {
      Map<String, Object> b = req.json();
      boolean on = Boolean.TRUE.equals(b.get("public"));
      gs.setPublicPage(on);
      gs.save();
      rec(req.user, "stats", "public", on ? "on" : "off");
      return Response.json(Map.of("public", on));
    }
    String op = req.q("op") == null ? "meta" : req.q("op");
    Response r = gs.api(op, req.query);
    if (r.status == 200 && op.equals("meta") && r.body != null) {
      Map<String, Object> m = new LinkedHashMap<>(Json.obj(Json.parse(new String(r.body, java.nio.charset.StandardCharsets.UTF_8))));
      LiveMap lm = map;
      String u = lm == null ? null : lm.url();
      if (u != null) {
        m.put("publicUrl", u.replaceFirst("map/$", "") + "stats/");
      }
      return Response.json(m);
    }
    return r;
  }

  public void setTools(ModerationService t) {
    this.tools = t;
  }

  /** Protokoll-Eintrag für eine Dashboard-Aktion. */
  private void rec(String user, String action, String target, String detail) {
    ModerationService t = tools;
    if (t != null) {
      t.audit.record(user, AuditLog.WEB, action, target, detail);
    }
  }
  private final Logger log;
  private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
  private volatile ServerSocket socket;
  /** Nachrichten pro Admin (Rückmeldungen von /mc-Befehlen, auch zeitversetzte). */
  private final Map<String, Deque<Object[]>> feeds = new ConcurrentHashMap<>();
  private final java.util.concurrent.atomic.AtomicLong seq = new java.util.concurrent.atomic.AtomicLong();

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

  public static final class Request {
    public String method;
    public String path;
    public final Map<String, String> query = new LinkedHashMap<>();
    final Map<String, String> headers = new LinkedHashMap<>();
    InputStream body;
    long length = -1;
    String user;
    /** IP der Verbindung (öffentliche Karte: nicht aus Headern, die fälscht jeder). */
    public String remote;

    String header(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }

    public String q(String k) {
      return query.get(k);
    }

    String cookie(String name) {
      String c = header("cookie");
      if (c == null) {
        return null;
      }
      for (String part : c.split(";")) {
        int eq = part.indexOf('=');
        if (eq > 0 && part.substring(0, eq).trim().equals(name)) {
          return part.substring(eq + 1).trim();
        }
      }
      return null;
    }

    String ip() {
      String f = header("x-forwarded-for");
      return f == null ? "direkt" : f.split(",")[0].trim();
    }

    Map<String, Object> json() throws IOException {
      if (length > MAX_JSON) {
        throw new UserException("Anfrage zu groß.");
      }
      byte[] b = body.readNBytes(MAX_JSON + 1);
      if (b.length > MAX_JSON) {
        throw new UserException("Anfrage zu groß.");
      }
      return b.length == 0 ? new LinkedHashMap<>() : Json.obj(Json.parse(new String(b, StandardCharsets.UTF_8)));
    }
  }

  public static final class Response {
    public int status = 200;
    public String type = "application/json; charset=utf-8";
    public byte[] body = new byte[0];
    public final Map<String, String> headers = new LinkedHashMap<>();

    public static Response json(Object o) {
      Response r = new Response();
      r.body = Json.write(o).getBytes(StandardCharsets.UTF_8);
      return r;
    }

    public static Response error(int status, String msg) {
      Response r = json(Map.of("error", msg));
      r.status = status;
      return r;
    }
  }

  private void handle(Socket c) {
    try (c) {
      c.setSoTimeout(60_000);
      InputStream in = new java.io.BufferedInputStream(c.getInputStream());
      Request req = parse(in);
      if (req == null) {
        return;
      }
      req.remote = c.getInetAddress() == null ? null : c.getInetAddress().getHostAddress();
      Response res;
      try {
        res = route(req);
      } catch (UserException e) {
        res = Response.error(400, e.getMessage());
      } catch (RuntimeException e) {
        Throwable u = Msg.unwrap(e);
        if (u instanceof UserException ue) {
          res = Response.error(400, ue.getMessage());
        } else {
          log.warn("Dashboard-Fehler bei " + req.method + " " + req.path, e);
          res = Response.error(500, "Interner Fehler: " + e.getMessage());
        }
      }
      write(c.getOutputStream(), res);
    } catch (IOException e) {
      // Verbindung abgebrochen
    }
  }

  static Request parse(InputStream in) throws IOException {
    String line = readLine(in);
    if (line == null || line.isEmpty()) {
      return null;
    }
    String[] parts = line.split(" ");
    if (parts.length < 3) {
      return null;
    }
    Request r = new Request();
    r.method = parts[0].toUpperCase(Locale.ROOT);
    String target = parts[1];
    int qm = target.indexOf('?');
    r.path = qm < 0 ? target : target.substring(0, qm);
    if (qm >= 0) {
      for (String kv : target.substring(qm + 1).split("&")) {
        if (kv.isEmpty()) {
          continue;
        }
        int eq = kv.indexOf('=');
        String k = URLDecoder.decode(eq < 0 ? kv : kv.substring(0, eq), StandardCharsets.UTF_8);
        String v = eq < 0 ? "" : URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
        r.query.put(k, v);
      }
    }
    for (int i = 0; i < 100; i++) {
      String h = readLine(in);
      if (h == null) {
        return null;
      }
      if (h.isEmpty()) {
        break;
      }
      int colon = h.indexOf(':');
      if (colon > 0) {
        r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
      }
    }
    String te = r.header("transfer-encoding");
    String cl = r.header("content-length");
    if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
      r.body = new ChunkedStream(in);
    } else if (cl != null) {
      r.length = Long.parseLong(cl.trim());
      r.body = new Tar.BoundedStream(in, r.length);
    } else {
      r.length = 0;
      r.body = InputStream.nullInputStream();
    }
    return r;
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) >= 0) {
      if (c == '\n') {
        break;
      }
      if (c != '\r') {
        b.write(c);
      }
      if (b.size() > 16384) {
        throw new IOException("Zeile zu lang");
      }
    }
    if (c < 0 && b.size() == 0) {
      return null;
    }
    return b.toString(StandardCharsets.ISO_8859_1);
  }

  private static void write(OutputStream raw, Response r) throws IOException {
    OutputStream out = new BufferedOutputStream(raw);
    StringBuilder h = new StringBuilder();
    h.append("HTTP/1.1 ").append(r.status).append(' ').append(reason(r.status)).append("\r\n");
    h.append("Content-Type: ").append(r.type).append("\r\n");
    h.append("Content-Length: ").append(r.body.length).append("\r\n");
    h.append("Connection: close\r\n");
    if (!r.headers.containsKey("Cache-Control")) {
      h.append("Cache-Control: no-store\r\n");
    }
    h.append("X-Content-Type-Options: nosniff\r\n");
    h.append("X-Frame-Options: DENY\r\n");
    h.append("Referrer-Policy: no-referrer\r\n");
    h.append("Content-Security-Policy: default-src 'self'; img-src 'self' data:; style-src 'self'; "
        + "script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'\r\n");
    for (Map.Entry<String, String> e : r.headers.entrySet()) {
      h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
    }
    h.append("\r\n");
    out.write(h.toString().getBytes(StandardCharsets.UTF_8));
    out.write(r.body);
    out.flush();
  }

  private static String reason(int s) {
    return switch (s) {
      case 200 -> "OK";
      case 400 -> "Bad Request";
      case 401 -> "Unauthorized";
      case 403 -> "Forbidden";
      case 404 -> "Not Found";
      case 302 -> "Found";
      case 405 -> "Method Not Allowed";
      case 413 -> "Payload Too Large";
      case 429 -> "Too Many Requests";
      case 503 -> "Service Unavailable";
      default -> "Error";
    };
  }

  /** Transfer-Encoding: chunked lesen. */
  static final class ChunkedStream extends InputStream {
    private final InputStream in;
    private long left;
    private boolean done;

    ChunkedStream(InputStream in) {
      this.in = in;
    }

    private boolean next() throws IOException {
      if (done) {
        return false;
      }
      if (left == 0) {
        String line = readLine(in);
        if (line == null) {
          done = true;
          return false;
        }
        if (line.isEmpty()) {
          line = readLine(in); // CRLF nach dem vorherigen Block
        }
        int semi = line.indexOf(';');
        left = Long.parseLong((semi < 0 ? line : line.substring(0, semi)).trim(), 16);
        if (left == 0) {
          while (true) { // Trailer
            String t = readLine(in);
            if (t == null || t.isEmpty()) {
              break;
            }
          }
          done = true;
          return false;
        }
      }
      return true;
    }

    @Override
    public int read() throws IOException {
      byte[] b = new byte[1];
      return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (!next()) {
        return -1;
      }
      int n = in.read(b, off, (int) Math.min(len, left));
      if (n < 0) {
        done = true;
        return -1;
      }
      left -= n;
      return n;
    }
  }

  // ================================================================ Routen

  Response route(Request req) throws IOException {
    String p = req.path;
    LiveMap m = map;
    if (publicMap) {
      if (p.equals("/") && req.method.equals("GET")) {
        Response r = new Response();
        r.status = 302;
        r.headers.put("Location", "/map/");
        return r;
      }
      ModpackCreator mp = modpacks;
      if (mp != null && p.startsWith("/pack/") && req.method.equals("GET")) {
        return mp.serve(p);
      }
      GameStats gs = gameStats;
      if (gs != null && (p.equals("/stats") || p.startsWith("/stats/")) && req.method.equals("GET")) {
        return gs.servePublic(p, req.query);
      }
      return m != null && (p.equals("/map") || p.startsWith("/map/")) ? m.handle(req, true)
          : Response.error(404, "Nicht gefunden");
    }
    if (m != null && (p.equals("/map") || p.startsWith("/map/"))) {
      return m.handle(req, false);
    }
    if (req.method.equals("GET") && !p.startsWith("/api/")) {
      return staticFile(p);
    }
    if (!p.startsWith("/api/")) {
      return Response.error(404, "Nicht gefunden");
    }
    // Schutz vor Cross-Site-Anfragen: eigener Header, den fremde Seiten nicht setzen dürfen
    if (!req.method.equals("GET") && !"1".equals(req.header("x-mcnet"))) {
      return Response.error(403, "Fehlender Header");
    }
    switch (p) {
      case "/api/register" -> {
        Map<String, Object> b = req.json();
        String name = accounts.register(Json.str(b, "code"), Json.str(b, "password"));
        if (!mc.isAdminName(name)) {
          accounts.remove(name);
          return Response.error(403, name + " ist kein Admin.");
        }
        log.info("Dashboard-Konto für " + name + " angelegt");
        rec(name, "web register", null, null);
        return withSession(Response.json(Map.of("name", name)), accounts.newSession(name), req);
      }
      case "/api/login" -> {
        Map<String, Object> b = req.json();
        String token = accounts.login(Json.str(b, "name"), Json.str(b, "password"), req.ip());
        String name = accounts.session(token);
        if (!mc.isAdminName(name)) {
          accounts.logout(token);
          return Response.error(403, name + " ist kein Admin mehr.");
        }
        log.info("Dashboard-Anmeldung: " + name + " (" + req.ip() + ")");
        rec(name, "web login", null, req.ip());
        return withSession(Response.json(Map.of("name", name)), token, req);
      }
      case "/api/logout" -> {
        accounts.logout(req.cookie(COOKIE));
        Response r = Response.json(Map.of("ok", true));
        r.headers.put("Set-Cookie", COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
        return r;
      }
      default -> {
        // alles Weitere nur angemeldet und als Admin
      }
    }
    String user = accounts.session(req.cookie(COOKIE));
    if (user == null) {
      return Response.error(401, "Bitte anmelden.");
    }
    if (!mc.isAdminName(user)) {
      accounts.logout(req.cookie(COOKIE));
      return Response.error(403, "Kein Admin mehr.");
    }
    req.user = user;
    return switch (p) {
      case "/api/me" -> Response.json(Map.of("name", user, "web", true));
      case "/api/action" -> action(req);
      case "/api/feed" -> feed(req);
      case "/api/logs" -> logs(req);
      case "/api/console" -> console(req);
      case "/api/files" -> files(req);
      case "/api/file" -> file(req);
      case "/api/world" -> world(req);
      case "/api/jar" -> jarUpload(req);
      case "/api/backups" -> backups(req);
      case "/api/packs" -> packs(req);
      case "/api/modpack" -> modpack(req);
      case "/api/gamestats" -> gameStatsApi(req);
      case "/api/nodes" -> nodes();
      case "/api/perf" -> Response.json(monitor().overview());
      case "/api/perf/series" -> Response.json(monitor().seriesJson(req.q("kind"), req.q("name"), req.q("range")));
      case "/api/perf/config" -> perfConfig(req);
      default -> Response.error(404, "Unbekannt");
    };
  }

  private volatile PerformanceMonitor monitor;

  public void setMonitor(PerformanceMonitor m) {
    this.monitor = m;
  }

  private PerformanceMonitor monitor() {
    PerformanceMonitor m = monitor;
    if (m == null) {
      throw new UserException("Leistungsüberwachung ist aus.");
    }
    return m;
  }

  private Response perfConfig(Request req) throws IOException {
    if (!req.method.equals("POST")) {
      return Response.error(405, "Nur POST");
    }
    String summary = monitor().setConfig(req.json());
    rec(req.user, "perf alerts", null, summary);
    return Response.json(monitor().config.toJson());
  }

  private Response withSession(Response r, String token, Request req) {
    String host = req.header("host");
    boolean https = "https".equalsIgnoreCase(req.header("x-forwarded-proto"))
        || (host != null && host.toLowerCase(Locale.ROOT).contains(".ts.net"));
    r.headers.put("Set-Cookie", COOKIE + "=" + token + "; Path=/; Max-Age="
        + WebAccounts.SESSION_TTL_MS / 1000 + "; HttpOnly; SameSite=Strict" + (https ? "; Secure" : ""));
    return r;
  }

  private WebCommandSource source(String user) {
    return new WebCommandSource(user, msg -> push(user, msg));
  }

  private void push(String user, String msg) {
    Deque<Object[]> d = feeds.computeIfAbsent(WebAccounts.key(user), k -> new ArrayDeque<>());
    synchronized (d) {
      d.addLast(new Object[] {seq.incrementAndGet(), msg});
      while (d.size() > 200) {
        d.removeFirst();
      }
    }
  }

  private Response action(Request req) throws IOException {
    Map<String, Object> b = req.json();
    String action = Json.str(b, "action");
    if (action == null) {
      throw new UserException("action fehlt");
    }
    WebCommandSource src = source(req.user);
    long before = seq.get();
    Object data = bridge.handle(src, action, b);
    if (data instanceof CompletableFuture<?> f) {
      try {
        data = f.get(60, TimeUnit.SECONDS);
      } catch (java.util.concurrent.ExecutionException e) {
        throw Msg.isExpected(e) ? (UserException) Msg.unwrap(e) : new UserException("Fehler: " + Msg.unwrap(e).getMessage());
      } catch (java.util.concurrent.TimeoutException e) {
        throw new UserException("Zeitüberschreitung");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("seq", before);
    return Response.json(out);
  }

  private Response feed(Request req) {
    long after = 0;
    try {
      after = Long.parseLong(req.q("after") == null ? "0" : req.q("after"));
    } catch (NumberFormatException ignored) {
      // 0
    }
    List<Object> out = new ArrayList<>();
    Deque<Object[]> d = feeds.get(WebAccounts.key(req.user));
    long last = seq.get();
    if (d != null) {
      synchronized (d) {
        for (Object[] m : d) {
          if ((long) m[0] > after) {
            out.add(Map.of("seq", m[0], "text", m[1]));
          }
        }
      }
    }
    return Response.json(Map.of("messages", out, "seq", last));
  }

  private ManagedServer server(Request req) {
    ManagedServer s = mgr.get(req.q("server"));
    if (s == null) {
      throw new UserException("Server gibt es nicht.");
    }
    return s;
  }

  private Response logs(Request req) {
    ManagedServer s = server(req);
    int lines = 300;
    try {
      lines = Math.max(10, Math.min(2000, Integer.parseInt(req.q("lines"))));
    } catch (RuntimeException ignored) {
      // Standard
    }
    String text = mgr.access().logsAsync(s, lines).join();
    return Response.json(Map.of("text", text));
  }

  private Response console(Request req) throws IOException {
    Map<String, Object> b = req.json();
    String server = Json.str(b, "server");
    String cmd = Json.str(b, "command");
    if (cmd == null || cmd.isBlank() || cmd.length() > 1000) {
      throw new UserException("Befehl fehlt.");
    }
    cmd = cmd.strip();
    if (cmd.startsWith("/")) {
      cmd = cmd.substring(1);
    }
    log.info("Dashboard-Konsole " + req.user + " @ " + server + ": " + cmd);
    rec(req.user, "console", server, cmd);
    String out = mgr.access().console(server, cmd).join();
    return Response.json(Map.of("output", out == null ? "" : out));
  }

  private Response files(Request req) throws IOException {
    ManagedServer s = server(req);
    List<Object> out = new ArrayList<>();
    for (ServerFiles.FileInfo f : mgr.access().listFiles(s.name, req.q("path"))) {
      out.add(Map.of("name", f.name(), "dir", f.dir(), "size", f.size()));
    }
    return Response.json(Map.of("files", out, "running", s.running, "node", s.node));
  }

  private Response file(Request req) throws IOException {
    ManagedServer s = server(req);
    String path = req.q("path");
    switch (req.method) {
      case "GET" -> {
        boolean download = "1".equals(req.q("download"));
        int max = download ? MAX_DOWNLOAD : MAX_TEXT;
        byte[] b = mgr.access().readFile(s.name, path, max + 1);
        if (b == null) {
          return Response.error(404, "Datei nicht gefunden.");
        }
        Response r = new Response();
        if (download) {
          if (b.length > MAX_DOWNLOAD) {
            return Response.error(413, "Zu groß für den Browser-Download (max. 64 MB) – bitte per scp holen.");
          }
          String fn = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
          r.type = "application/octet-stream";
          r.headers.put("Content-Disposition", "attachment; filename=\"" + fn.replace("\"", "") + "\"");
          r.body = b;
          return r;
        }
        if (b.length > MAX_TEXT) {
          return Response.error(413, "Zu groß für den Editor – bitte herunterladen.");
        }
        return Response.json(Map.of("text", new String(b, StandardCharsets.UTF_8)));
      }
      case "PUT" -> {
        if (req.length > MAX_UPLOAD) {
          return Response.error(413, "Datei zu groß (max. 4 GB).");
        }
        InputStream body = req.body;
        long size = req.length;
        Path tmp = null;
        if (size < 0) { // chunked → erst zwischenspeichern, damit die Größe feststeht
          tmp = Files.createTempFile("mcnet-upload-", ".bin");
          try (OutputStream o = Files.newOutputStream(tmp)) {
            size = new Tar.BoundedStream(body, MAX_UPLOAD + 1).transferTo(o);
          }
          if (size > MAX_UPLOAD) {
            Files.deleteIfExists(tmp);
            return Response.error(413, "Datei zu groß (max. 4 GB).");
          }
          body = Files.newInputStream(tmp);
        }
        try {
          mgr.access().writeFile(s.name, path, body, size);
        } finally {
          body.close();
          if (tmp != null) {
            Files.deleteIfExists(tmp);
          }
        }
        log.info("Dashboard: " + req.user + " hat " + s.name + "/" + path + " gespeichert (" + size + " Bytes)");
        rec(req.user, "file save", s.name, path);
        return Response.json(Map.of("ok", true, "size", size));
      }
      case "DELETE" -> {
        mgr.access().deleteFile(s.name, path);
        log.info("Dashboard: " + req.user + " hat " + s.name + "/" + path + " gelöscht");
        rec(req.user, "file delete", s.name, path);
        return Response.json(Map.of("ok", true));
      }
      default -> {
        return Response.error(400, "Methode nicht erlaubt.");
      }
    }
  }

  private Response world(Request req) throws IOException {
    if (!req.method.equals("PUT")) {
      return Response.error(400, "PUT erwartet.");
    }
    ManagedServer s = server(req);
    Path zip = Files.createTempFile("mcnet-world-", ".zip");
    try {
      long n;
      try (OutputStream o = Files.newOutputStream(zip)) {
        n = new Tar.BoundedStream(req.body, MAX_UPLOAD + 1).transferTo(o);
      }
      if (n > MAX_UPLOAD) {
        return Response.error(413, "Welt zu groß (max. 4 GB).");
      }
      mgr.worlds().installWorldZip(s.name, zip).join();
      log.info("Dashboard: " + req.user + " hat eine Welt in " + s.name + " hochgeladen (" + n + " Bytes)");
      rec(req.user, "world upload", s.name, (n / 1_048_576) + " MB");
      return Response.json(Map.of("ok", true));
    } finally {
      Files.deleteIfExists(zip);
    }
  }

  /** Eigene Server-Jar hochladen: liegt dann 24 h bereit für /mc create … custom jar=upload:&lt;id&gt;. */
  private Response jarUpload(Request req) throws IOException {
    if (!req.method.equals("PUT")) {
      return Response.error(400, "PUT erwartet.");
    }
    if (req.length > JarInstaller.MAX_BYTES) {
      return Response.error(413, "Jar zu groß (max. 512 MB).");
    }
    String id = JarInstaller.stage(mgr.jarStage(), req.body, JarInstaller.MAX_BYTES);
    Path f = mgr.jarStage().resolve(id + ".jar");
    JarInstaller.Info info;
    try {
      info = JarInstaller.inspect(f);
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(f);
      throw e;
    }
    long size = Files.size(f);
    log.info("Dashboard: " + req.user + " hat eine Server-Jar hochgeladen (" + info.software() + ", " + size + " Bytes)");
    rec(req.user, "jar upload", null, info.software() + (info.version() != null ? " " + info.version() : ""));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("jar", "upload:" + id);
    out.put("kind", info.kind().id);
    out.put("kindLabel", info.kind().label);
    out.put("software", info.software());
    out.put("version", info.version());
    out.put("size", size);
    return Response.json(out);
  }

  /** GET: Einstellungen (ohne server) bzw. Backups eines Servers. Ändern läuft über /mc backup(s). */
  private Response backups(Request req) throws IOException {
    BackupService b = mgr.backups();
    if (b == null) {
      return Response.error(503, "Backups sind noch nicht bereit.");
    }
    String name = req.q("server");
    if (name == null || name.isBlank()) {
      return Response.json(b.status());
    }
    ManagedServer s = server(req);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("server", s.name);
    out.put("auto", !mgr.netState().backupExcluded(s.name));
    out.put("backups", b.list(s.name).stream().map(BackupService.Entry::json).toList());
    return Response.json(out);
  }

  /** GET: Katalog bzw. Stand eines Servers; POST: eigenes Paket speichern/löschen. An/aus über /mc packs. */
  private Response packs(Request req) throws IOException {
    PluginPacks pk = mgr.packs();
    if (pk == null) {
      return Response.error(503, "Pakete sind noch nicht bereit.");
    }
    if (req.method.equals("POST")) {
      Map<String, Object> b = req.json();
      String op = Json.str(b, "op");
      if ("delete".equals(op)) {
        pk.deleteCustom(Json.str(b, "id"));
        rec(req.user, "pack delete", null, Json.str(b, "id"));
        return Response.json(Map.of("ok", true));
      }
      List<String> slugs = new ArrayList<>();
      for (Object o : Json.arr(b.get("slugs"))) {
        slugs.add(String.valueOf(o));
      }
      String id = Json.str(b, "id");
      PluginPacks.Pack p = pk.saveCustom(Json.str(b, "name"), Json.str(b, "description"), slugs,
          id == null || id.isBlank() ? null : id);
      rec(req.user, "pack save", null, p.id() + ": " + String.join(", ", p.items().get("any")));
      return Response.json(p.json());
    }
    String name = req.q("server");
    Map<String, Object> out = new LinkedHashMap<>();
    if (name == null || name.isBlank()) {
      out.put("packs", pk.all().stream().map(PluginPacks.Pack::json).toList());
      return Response.json(out);
    }
    ManagedServer s = server(req);
    java.util.Set<String> on = mgr.netState().serverPacks(s.name);
    List<Object> list = new ArrayList<>();
    for (PluginPacks.Pack p : pk.all()) {
      Map<String, Object> m = p.json();
      m.put("enabled", on.contains(p.id()));
      m.put("here", PluginPacks.itemsFor(p, s));
      list.add(m);
    }
    out.put("platform", PluginPacks.platform(s));
    out.put("packs", list);
    out.put("installed", mgr.netState().packFiles(s.name));
    out.put("running", s.running);
    return Response.json(out);
  }

  /** Modpack-Ersteller: GET Stand · POST {op,…} · PUT/DELETE Config-Dateien (&path=config/…). */
  private Response modpack(Request req) throws IOException {
    ModpackCreator mp = modpacks;
    if (mp == null) {
      return Response.error(503, "Modpack-Ersteller ist noch nicht bereit.");
    }
    ManagedServer s = server(req);
    switch (req.method) {
      case "GET" -> {
        return Response.json(mp.view(s.name));
      }
      case "PUT" -> {
        mp.putConfig(s.name, req.q("path"), req.body, 512 * 1024);
        rec(req.user, "modpack config", s.name, req.q("path"));
        return Response.json(mp.view(s.name));
      }
      case "DELETE" -> {
        mp.deleteConfig(s.name, req.q("path"));
        rec(req.user, "modpack config delete", s.name, req.q("path"));
        return Response.json(mp.view(s.name));
      }
      case "POST" -> {
        Map<String, Object> b = req.json();
        String op = String.valueOf(b.getOrDefault("op", ""));
        String project = Json.str(b, "project");
        Map<String, Object> out = new LinkedHashMap<>();
        switch (op) {
          case "search" -> out.put("hits", mp.search(s.name, Json.str(b, "query"), String.valueOf(b.getOrDefault("kind", "mod")))
              .stream().map(ModpackCreator.Hit::json).toList());
          case "add" -> {
            List<ModpackCreator.Entry> added = mp.add(s.name, project, String.valueOf(b.getOrDefault("kind", "mod")));
            rec(req.user, "modpack add", s.name, added.stream().map(ModpackCreator.Entry::slug).toList().toString());
            out.put("added", added.stream().map(ModpackCreator.Entry::slug).toList());
          }
          case "remove" -> {
            List<String> gone = mp.remove(s.name, project);
            rec(req.user, "modpack remove", s.name, gone.toString());
            out.put("removed", gone);
          }
          case "side" -> mp.setSide(s.name, project, Json.str(b, "side"));
          case "meta" -> mp.setMeta(s.name, Json.str(b, "name"), Json.str(b, "loaderVersion"));
          case "update" -> out.put("changed", mp.updateAll(s.name));
          case "apply" -> {
            List<String> steps = new ArrayList<>();
            out.put("message", mp.apply(s.name, steps::add));
            out.put("steps", steps);
            rec(req.user, "modpack apply", s.name, String.valueOf(out.get("message")));
          }
          case "newlink" -> {
            out.put("link", mp.newToken(s.name));
            rec(req.user, "modpack newlink", s.name, null);
          }
          default -> {
            return Response.error(400, "Unbekannte Aktion.");
          }
        }
        out.put("view", mp.view(s.name));
        return Response.json(out);
      }
      default -> {
        return Response.error(405, "Methode nicht erlaubt.");
      }
    }
  }

  private Response nodes() {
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
    return Response.json(Map.of("nodes", out));
  }

  // ================================================================ statische Dateien

  private static final Map<String, String> STATIC = Map.of(
      "/", "index.html", "/index.html", "index.html", "/app.js", "app.js", "/style.css", "style.css");

  private Response staticFile(String path) throws IOException {
    String f = STATIC.get(path);
    if (f == null) {
      return Response.error(404, "Nicht gefunden");
    }
    try (InputStream in = Web.class.getResourceAsStream("/web/" + f)) {
      if (in == null) {
        return Response.error(404, "Nicht gefunden");
      }
      Response r = new Response();
      r.body = in.readAllBytes();
      r.type = f.endsWith(".html") ? "text/html; charset=utf-8"
          : f.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8";
      return r;
    }
  }
}
