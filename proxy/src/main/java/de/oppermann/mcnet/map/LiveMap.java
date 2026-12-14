package de.oppermann.mcnet.map;

import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebRequest;
import de.oppermann.mcnet.web.WebResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;

/**
 * Live-Karte: Draufsicht der Welten (aus den Region-Dateien gemalt, ohne Plugin auf den Servern)
 * und Spielerpositionen per RCON. Kacheln werden erst gemalt, wenn jemand hinschaut, und auf
 * Hetzner zwischengespeichert; geänderte Regionen werden beim nächsten Ansehen neu gemalt.
 *
 * <p>Kachel-Koordinaten: Zoom 0 = eine Region (512×512 Blöcke) pro Kachel; Zoom -k = 2^k × 2^k Regionen
 * pro Kachel (verkleinert auf 512 px).
 */
public final class LiveMap {

  static final int MIN_ZOOM = -5;
  static final int MAX_REGION_BYTES = 96 << 20;
  private static final long INDEX_TTL_MS = 30_000;
  private static final long DIMS_TTL_MS = 5 * 60_000;
  private static final long POS_MAX_AGE_MS = 20_000;
  private static final int MAX_QUEUE = 400;

  /** Eine Dimension: id für URLs, Anzeigename, Ordner mit den Region-Dateien (relativ zum Server). */
  public record Dim(String id, String label, String dir, RegionRenderer.Kind kind) {
  }

  /** Letzte bekannte Position eines Spielers. */
  public record Pos(String name, double x, double y, double z, String dim, long t) {
  }

  private record Index(Map<Long, Long> regions, long at, boolean live) {
  }

  private record Dims(List<Dim> dims, long at) {
  }

  private final ServerManager mgr;
  private final NetworkState state;
  private final Path cache;
  private final Logger log;
  private final ExecutorService render = Executors.newSingleThreadExecutor(r -> {
    Thread t = new Thread(r, "mcnet-map-render");
    t.setDaemon(true);
    t.setPriority(Thread.MIN_PRIORITY); // Server und Proxy gehen vor
    return t;
  });
  private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
  private final Map<String, CompletableFuture<byte[]>> inflight = new ConcurrentHashMap<>();
  private final AtomicInteger queued = new AtomicInteger();
  private final Map<String, Index> indexes = new ConcurrentHashMap<>();
  private final Map<String, Dims> dims = new ConcurrentHashMap<>();
  /** Server → Spielername → Position. */
  private final Map<String, Map<String, Pos>> positions = new ConcurrentHashMap<>();
  /** Server/Dimension mit Chunks im alten Format (vor 1.18). */
  private final Map<String, Boolean> legacy = new ConcurrentHashMap<>();
  private volatile java.util.function.Supplier<List<Player>> online = List::of;
  private volatile String publicUrl;

  private volatile boolean rebuild;

  private volatile int publicPort = 8100;

  private static final Pattern REGION = Pattern.compile("r\\.(-?\\d{1,6})\\.(-?\\d{1,6})\\.mca");

  private static final Pattern POS = Pattern.compile(
      "\\[\\s*(-?[0-9.]+(?:E-?[0-9]+)?)d?\\s*,\\s*(-?[0-9.]+(?:E-?[0-9]+)?)d?\\s*,\\s*(-?[0-9.]+(?:E-?[0-9]+)?)d?\\s*]");

  private static final Pattern DIM = Pattern.compile("\"([a-z0-9_.\\-]+:[a-z0-9_./\\-]+)\"");

  private static final Pattern TILE = Pattern.compile(
      "/map/tile/([a-z0-9_\\-]{1,32})/([a-z0-9_.\\-~]{1,80})/(-?\\d)/(-?\\d{1,7})_(-?\\d{1,7})\\.png");

  private final Map<String, int[]> rate = new ConcurrentHashMap<>();

  private volatile long rateWindow;

  public LiveMap(ServerManager mgr, NetworkState state, Path cache, Logger log) {
    this.mgr = mgr;
    this.state = state;
    this.cache = cache;
    this.log = log;
    checkCacheVersion();
  }

  /** Nach einem Renderer-Update alle eingeschalteten Karten im Hintergrund neu malen. */
  public void rebuildIfNeeded() {
    if (!rebuild) {
      return;
    }
    rebuild = false;
    for (ManagedServer s : servers()) {
      prerender(s, done -> log.info("Live-Karte neu gemalt: " + done));
    }
  }

  /** Neuer Renderer (anderes Aussehen, Fehler behoben) → alte Kacheln wegwerfen. */
  private void checkCacheVersion() {
    Path v = cache.resolve("version.txt");
    String want = Integer.toString(RegionRenderer.VERSION);
    try {
      String have = Files.exists(v) ? Files.readString(v).strip() : null;
      if (want.equals(have)) {
        return;
      }
      if (Files.isDirectory(cache)) {
        try (Stream<Path> s = Files.list(cache)) {
          for (Path p : s.toList()) {
            if (Files.isDirectory(p)) {
              clear(p.getFileName().toString());
            }
          }
        }
        log.info("Live-Karte: neuer Renderer (Version " + want + ") – Kacheln werden neu gemalt");
        rebuild = true;
      }
      Files.createDirectories(cache);
      Files.writeString(v, want);
    } catch (IOException e) {
      log.warn("Karten-Cache: " + e.getMessage());
    }
  }

  public void setOnline(java.util.function.Supplier<List<Player>> online) {
    this.online = online;
  }

  /** MCNET_MAP_URL (leer = automatisch aus der Netzwerk-Adresse und dem öffentlichen Port). */
  public void setPublicUrl(String url, int port) {
    this.publicUrl = url == null || url.isBlank() ? null : url.strip();
    this.publicPort = port;
  }

  /** Link zur Karte für /map, oder null wenn unbekannt. */
  public String url() {
    String u = publicUrl;
    if (u != null) {
      return u.endsWith("/") ? u : u + "/";
    }
    String a = state.address();
    if (a == null || a.isBlank() || publicPort <= 0) {
      return null;
    }
    String host = a.replaceFirst(":\\d+$", ""); // Adresse kann den Minecraft-Port enthalten
    return "http://" + host + (publicPort == 80 ? "" : ":" + publicPort) + "/map/";
  }

  public void stop() {
    render.shutdownNow();
    io.shutdownNow();
  }

  // ================================================================ Server & Dimensionen

  public boolean enabled(String server) {
    return state.hasLiveMap(server) && mgr.get(server) != null;
  }

  /** Server mit Karte (für die Auswahl im Viewer). */
  public List<ManagedServer> servers() {
    List<ManagedServer> out = new ArrayList<>();
    for (String n : state.liveMaps()) {
      ManagedServer s = mgr.get(n);
      if (s != null) {
        out.add(s);
      }
    }
    return out;
  }

  /** Dimensionen eines Servers (gefunden über die Region-Ordner). */
  public List<Dim> dims(ManagedServer s) {
    Dims d = dims.get(s.name);
    long now = System.currentTimeMillis();
    if (d != null && now - d.at() < DIMS_TTL_MS) {
      return d.dims();
    }
    if (!mgr.access().nodeAwake(s)) {
      return d != null ? d.dims() : dimsFromCache(s.name);
    }
    try {
      List<Dim> found = discover(mgr.filesOf(s), s.name);
      dims.put(s.name, new Dims(found, now));
      return found;
    } catch (IOException | RuntimeException e) {
      log.debug("Karte " + s.name + ": Dimensionen nicht lesbar: " + e.getMessage());
      return d != null ? d.dims() : dimsFromCache(s.name);
    }
  }

  /** level-name aus server.properties (Standard "world"). */
  public static String levelName(ServerFiles fs, String server) throws IOException {
    byte[] b = fs.read(server + "/server.properties", 256 * 1024);
    if (b != null) {
      for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
        String l = line.strip();
        if (l.startsWith("level-name=")) {
          String v = l.substring("level-name=".length()).strip();
          if (!v.isEmpty() && ServerFiles.SEGMENT.matcher(v).matches()) {
            return v;
          }
        }
      }
    }
    return "world";
  }

  static List<Dim> discover(ServerFiles fs, String server) throws IOException {
    String lvl = levelName(fs, server);
    List<Dim> out = new ArrayList<>();
    String[][] vanilla = {
        {"overworld", "Oberwelt", "SURFACE", lvl + "/region", lvl + "/dimensions/minecraft/overworld/region"},
        {"nether", "Nether", "CEILING", lvl + "/DIM-1/region", lvl + "_nether/DIM-1/region",
            lvl + "/dimensions/minecraft/the_nether/region", lvl + "_nether/dimensions/minecraft/the_nether/region"},
        {"end", "End", "SURFACE", lvl + "/DIM1/region", lvl + "_the_end/DIM1/region",
            lvl + "/dimensions/minecraft/the_end/region", lvl + "_the_end/dimensions/minecraft/the_end/region"}};
    for (String[] v : vanilla) {
      for (int i = 3; i < v.length; i++) {
        if (hasRegions(fs, server + "/" + v[i])) {
          out.add(new Dim(v[0], v[1], v[i], RegionRenderer.Kind.valueOf(v[2])));
          break;
        }
      }
    }
    // Dimensionen aus Mods/Datapacks: world/dimensions/<namespace>/<name>/region
    for (ServerFiles.FileInfo ns : fs.list(server + "/" + lvl + "/dimensions")) {
      if (!ns.dir() || ns.name().equals("minecraft")) {
        continue;
      }
      for (ServerFiles.FileInfo dim : fs.list(server + "/" + lvl + "/dimensions/" + ns.name())) {
        String dir = lvl + "/dimensions/" + ns.name() + "/" + dim.name() + "/region";
        if (dim.dir() && hasRegions(fs, server + "/" + dir) && out.size() < 24) {
          String id = (ns.name() + "~" + dim.name()).toLowerCase(Locale.ROOT);
          if (id.matches("[a-z0-9_.\\-~]{1,80}")) {
            String label = dim.name().replace('_', ' ');
            boolean ceiling = id.contains("nether") || id.contains("undergarden") || id.contains("deep");
            out.add(new Dim(id, Character.toUpperCase(label.charAt(0)) + label.substring(1), dir,
                ceiling ? RegionRenderer.Kind.CEILING : RegionRenderer.Kind.SURFACE));
          }
        }
      }
    }
    return out;
  }

  private static boolean hasRegions(ServerFiles fs, String rel) throws IOException {
    try {
      for (ServerFiles.FileInfo f : fs.list(rel)) {
        if (!f.dir() && f.name().endsWith(".mca") && f.size() > 8192) {
          return true;
        }
      }
    } catch (UserException e) {
      return false; // ungültiger Pfad
    }
    return false;
  }

  /** Knoten schläft: Dimensionen aus dem Kachel-Cache ableiten. */
  private List<Dim> dimsFromCache(String server) {
    List<Dim> out = new ArrayList<>();
    Path dir = cache.resolve(server);
    if (!Files.isDirectory(dir)) {
      return out;
    }
    try (Stream<Path> s = Files.list(dir)) {
      for (Path p : s.sorted().toList()) {
        String id = p.getFileName().toString();
        String label = switch (id) {
          case "overworld" -> "Oberwelt";
          case "nether" -> "Nether";
          case "end" -> "End";
          default -> id.substring(id.indexOf('~') + 1);
        };
        out.add(new Dim(id, label, null, id.equals("nether") ? RegionRenderer.Kind.CEILING : RegionRenderer.Kind.SURFACE));
      }
    } catch (IOException e) {
      // egal
    }
    out.sort(Comparator.comparingInt(d -> switch (d.id()) {
      case "overworld" -> 0;
      case "nether" -> 1;
      case "end" -> 2;
      default -> 3;
    }));
    return out;
  }

  Dim dim(ManagedServer s, String id) {
    for (Dim d : dims(s)) {
      if (d.id().equals(id)) {
        return d;
      }
    }
    return null;
  }

  // ================================================================ Regionen

  static long key(int x, int z) {
    return ((long) x << 32) | (z & 0xFFFFFFFFL);
  }

  /** Region → Änderungszeit (ms). Höchstens alle 30 s neu gelesen. */
  Map<Long, Long> regions(ManagedServer s, Dim d) {
    String k = s.name + "/" + d.id();
    Index i = indexes.get(k);
    long now = System.currentTimeMillis();
    if (i != null && (now - i.at() < INDEX_TTL_MS || !i.live() && !mgr.access().nodeAwake(s))) {
      return i.regions();
    }
    if (d.dir() == null || !mgr.access().nodeAwake(s)) {
      Map<Long, Long> fromCache = regionsFromCache(s.name, d.id());
      indexes.put(k, new Index(fromCache, now, false));
      return fromCache;
    }
    Map<Long, Long> m = new LinkedHashMap<>();
    try {
      for (ServerFiles.FileInfo f : mgr.filesOf(s).list(s.name + "/" + d.dir())) {
        Matcher mt = REGION.matcher(f.name());
        if (!f.dir() && f.size() > 8192 && mt.matches()) {
          m.put(key(Integer.parseInt(mt.group(1)), Integer.parseInt(mt.group(2))), f.mtime());
        }
      }
    } catch (IOException | RuntimeException e) {
      log.debug("Karte " + k + ": Regionen nicht lesbar: " + e.getMessage());
      return i != null ? i.regions() : regionsFromCache(s.name, d.id());
    }
    indexes.put(k, new Index(m, now, true));
    return m;
  }

  private Map<Long, Long> regionsFromCache(String server, String dim) {
    Map<Long, Long> m = new LinkedHashMap<>();
    Path dir = cache.resolve(server).resolve(dim).resolve("0");
    if (!Files.isDirectory(dir)) {
      return m;
    }
    try (Stream<Path> st = Files.list(dir)) {
      for (Path p : st.toList()) {
        Matcher mt = Pattern.compile("(-?\\d+)_(-?\\d+)\\.png").matcher(p.getFileName().toString());
        if (mt.matches()) {
          m.put(key(Integer.parseInt(mt.group(1)), Integer.parseInt(mt.group(2))), 0L);
        }
      }
    } catch (IOException e) {
      // egal
    }
    return m;
  }

  /** Neueste Änderung aller Regionen, die eine Kachel abdeckt (-1 = keine). */
  static long coverVersion(Map<Long, Long> regions, int zoom, int tx, int tz) {
    int n = 1 << -zoom;
    long best = -1;
    for (Map.Entry<Long, Long> e : regions.entrySet()) {
      int rx = (int) (e.getKey() >> 32);
      int rz = (int) (long) e.getKey();
      if (Math.floorDiv(rx, n) == tx && Math.floorDiv(rz, n) == tz) {
        best = Math.max(best, e.getValue());
      }
    }
    return best;
  }

  // ================================================================ Kacheln

  Path tilePath(String server, String dim, int zoom, int x, int z) {
    return cache.resolve(server).resolve(dim).resolve(Integer.toString(zoom)).resolve(x + "_" + z + ".png");
  }

  /**
   * PNG einer Kachel – aus dem Cache oder frisch gemalt. Wartet höchstens waitMs; null = (noch) nicht da.
   * Wirft UserException, wenn es die Kachel nicht gibt.
   */
  byte[] tile(ManagedServer s, Dim d, int zoom, int x, int z, long waitMs) throws IOException, TimeoutException {
    if (zoom > 0 || zoom < MIN_ZOOM) {
      throw new UserException(I18n.tr("livemap.zoom_ausserhalb"));
    }
    Map<Long, Long> regions = regions(s, d);
    long version = coverVersion(regions, zoom, x, z);
    if (version < 0) {
      return null;
    }
    Path p = tilePath(s.name, d.id(), zoom, x, z);
    if (fresh(p, version)) {
      return Files.readAllBytes(p);
    }
    String k = s.name + "/" + d.id() + "/" + zoom + "/" + x + "/" + z;
    CompletableFuture<byte[]> f = inflight.get(k);
    if (f == null) {
      if (queued.get() >= MAX_QUEUE) {
        throw new TimeoutException(I18n.tr("livemap.karte_ist_gerade_ausgelastet"));
      }
      CompletableFuture<byte[]> nf = new CompletableFuture<>();
      f = inflight.putIfAbsent(k, nf);
      if (f == null) {
        f = nf;
        queued.incrementAndGet();
        render.execute(() -> {
          try {
            ensure(s, d, zoom, x, z, regions);
            nf.complete(Files.exists(p) ? Files.readAllBytes(p) : null);
          } catch (Throwable t) {
            nf.completeExceptionally(t);
          } finally {
            queued.decrementAndGet();
            inflight.remove(k);
          }
        });
      }
    }
    try {
      return f.get(waitMs, TimeUnit.MILLISECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TimeoutException("abgebrochen");
    } catch (java.util.concurrent.ExecutionException e) {
      Throwable c = e.getCause();
      throw c instanceof IOException io ? io : new IOException(c == null ? I18n.tr("common.error") : c.getMessage());
    }
  }

  private static boolean fresh(Path p, long version) {
    try {
      return Files.exists(p) && Files.getLastModifiedTime(p).toMillis() >= version;
    } catch (IOException e) {
      return false;
    }
  }

  /** Läuft im Render-Thread: malt eine Kachel (und rekursiv die nötigen feineren). Liefert Pixel oder null. */
  private int[] ensure(ManagedServer s, Dim d, int zoom, int x, int z, Map<Long, Long> regions) throws IOException {
    long version = coverVersion(regions, zoom, x, z);
    if (version < 0) {
      return null;
    }
    Path p = tilePath(s.name, d.id(), zoom, x, z);
    if (fresh(p, version)) {
      try {
        return RegionRenderer.unpng(Files.readAllBytes(p), RegionRenderer.SIZE, RegionRenderer.SIZE);
      } catch (IOException bad) {
        // kaputte Cache-Datei: neu malen
      }
    }
    int[] px;
    if (zoom == 0) {
      if (d.dir() == null || !mgr.access().nodeAwake(s)) {
        return null; // Knoten schläft: nichts Neues
      }
      byte[] mca = mgr.filesOf(s).read(s.name + "/" + d.dir() + "/r." + x + "." + z + ".mca", MAX_REGION_BYTES);
      if (mca == null) {
        return null;
      }
      long t0 = System.nanoTime();
      RegionRenderer.Result r = RegionRenderer.renderRegion(mca, d.kind());
      if (r.skippedOld() > 0 && r.chunks() == 0) {
        legacy.put(s.name + "/" + d.id(), true);
      }
      log.debug("Karte " + s.name + "/" + d.id() + " r." + x + "." + z + ": " + r.chunks() + " Chunks in "
          + (System.nanoTime() - t0) / 1_000_000 + " ms");
      if (r.chunks() == 0 && (r.parsed() > 0 || r.errors() > 0)) {
        log.warn("Karte " + s.name + "/" + d.id() + " r." + x + "." + z + ": " + r.parsed() + " Chunks gelesen, "
            + r.errors() + " Fehler, aber nichts Sichtbares (DataVersion " + r.dataVersion() + ") – unbekanntes Format?");
      }
      px = r.argb();
    } else {
      int[] nw = ensure(s, d, zoom + 1, 2 * x, 2 * z, regions);
      int[] ne = ensure(s, d, zoom + 1, 2 * x + 1, 2 * z, regions);
      int[] sw = ensure(s, d, zoom + 1, 2 * x, 2 * z + 1, regions);
      int[] se = ensure(s, d, zoom + 1, 2 * x + 1, 2 * z + 1, regions);
      if (nw == null && ne == null && sw == null && se == null) {
        return null;
      }
      px = RegionRenderer.downscale(nw, ne, sw, se);
    }
    write(p, RegionRenderer.png(px, RegionRenderer.SIZE, RegionRenderer.SIZE), Math.max(System.currentTimeMillis(), version));
    return px;
  }

  private static void write(Path p, byte[] png, long mtime) throws IOException {
    Files.createDirectories(p.getParent());
    Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
    Files.write(tmp, png);
    Files.setLastModifiedTime(tmp, FileTime.fromMillis(mtime));
    Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
  }

  boolean legacy(String server, String dim) {
    return legacy.containsKey(server + "/" + dim);
  }

  /** Für /mc livemap <server> info: Dimensionen, Regionen und ein Probe-Malen der neuesten Region. */
  public List<String> diagnose(ManagedServer s) {
    List<String> out = new ArrayList<>();
    refresh(s.name);
    out.add(I18n.tr("livemap.knoten_server", "node", s.node, "value", (mgr.access().nodeAwake(s) ? I18n.tr("livemap.erreichbar") : I18n.tr("livemap.schlaeft")), "value2", (s.running ? I18n.tr("livemap.laeuft") : I18n.tr("livemap.aus"))));
    List<Dim> ds = dims(s);
    if (ds.isEmpty()) {
      out.add(I18n.tr("livemap.keine_welt_mit_region_dateien"));
    }
    for (Dim d : ds) {
      Map<Long, Long> regions = regions(s, d);
      String line = I18n.tr("livemap.regionen", "d", d.label(), "dir", d.dir(), "size", regions.size());
      long newest = regions.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(Long.MIN_VALUE);
      if (newest != Long.MIN_VALUE && d.dir() != null && mgr.access().nodeAwake(s)) {
        int x = (int) (newest >> 32);
        int z = (int) newest;
        try {
          CompletableFuture<String> f = CompletableFuture.supplyAsync(() -> {
            try {
              byte[] mca = mgr.filesOf(s).read(s.name + "/" + d.dir() + "/r." + x + "." + z + ".mca", MAX_REGION_BYTES);
              long t0 = System.nanoTime();
              RegionRenderer.Result r = RegionRenderer.renderRegion(mca, d.kind());
              return I18n.tr("livemap.probe_r_kb_gemalt_gelesen", "x", x, "z", z, "value", (mca == null ? 0 : mca.length / 1024), "chunks", r.chunks(), "parsed", r.parsed(), "skippedOld", r.skippedOld(), "errors", r.errors(), "dataVersion", r.dataVersion(), "value2", (System.nanoTime() - t0) / 1_000_000, "value3", (r.skipped().isEmpty() ? "" : I18n.tr("livemap.uebersprungen", "skippedText", r.skippedText())));
            } catch (IOException e) {
              return I18n.tr("livemap.probe_fehlgeschlagen", "message", e.getMessage());
            }
          }, render);
          line += f.get(2, TimeUnit.MINUTES);
        } catch (Exception e) {
          line += I18n.tr("livemap.probe_abgebrochen", "message", e.getMessage());
        }
      }
      out.add(line);
    }
    int cached = 0;
    try (Stream<Path> w = Files.isDirectory(cache.resolve(s.name)) ? Files.walk(cache.resolve(s.name)) : Stream.empty()) {
      cached = (int) w.filter(p -> p.toString().endsWith(".png")).count();
    } catch (IOException e) {
      // egal
    }
    out.add(I18n.tr("livemap.kacheln_im_zwischenspeicher_warteschlange", "cached", cached, "queued", queued.get()));
    return out;
  }

  /** Ganze Karte im Hintergrund malen (nach dem Einschalten): erst alle Regionen, dann die Übersichten. */
  public void prerender(ManagedServer s, Consumer<String> done) {
    io.execute(() -> {
      int count = 0;
      for (Dim d : dims(s)) {
        Map<Long, Long> regions = regions(s, d);
        for (int zoom = 0; zoom >= MIN_ZOOM; zoom--) {
          java.util.Set<Long> tiles = new java.util.LinkedHashSet<>();
          int n = 1 << -zoom;
          for (long k : regions.keySet()) {
            tiles.add(key(Math.floorDiv((int) (k >> 32), n), Math.floorDiv((int) k, n)));
          }
          for (long t : tiles) {
            try {
              tile(s, d, zoom, (int) (t >> 32), (int) t, 10 * 60_000L);
              if (zoom == 0) {
                count++;
              }
            } catch (IOException | TimeoutException | RuntimeException e) {
              log.debug("Karte vorrendern " + s.name + ": " + e.getMessage());
            }
            if (Thread.currentThread().isInterrupted()) {
              return;
            }
          }
        }
      }
      done.accept(I18n.tr("livemap.regionen_gemalt", "name", s.name, "count", count));
    });
  }

  /** Karte ausgeschaltet oder Server gelöscht: Cache weg. */
  public void clear(String server) {
    indexes.keySet().removeIf(k -> k.startsWith(server + "/"));
    dims.remove(server);
    positions.remove(server);
    Path dir = cache.resolve(server);
    if (!Files.isDirectory(dir) || !dir.normalize().startsWith(cache.normalize())) {
      return;
    }
    try (Stream<Path> w = Files.walk(dir)) {
      for (Path p : w.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(p);
      }
    } catch (IOException e) {
      log.warn("Karten-Cache von " + server + " nicht gelöscht: " + e.getMessage());
    }
  }

  /** Cache von Servern aufräumen, die es nicht mehr gibt oder deren Karte aus ist. */
  public void cleanup() {
    if (!Files.isDirectory(cache)) {
      return;
    }
    try (Stream<Path> s = Files.list(cache)) {
      for (Path p : s.toList()) {
        String name = p.getFileName().toString();
        if (!enabled(name)) {
          clear(name);
        }
      }
    } catch (IOException e) {
      // egal
    }
  }

  // ================================================================ Spieler

  /** Positionen aller sichtbaren Spieler auf Servern mit Karte holen (alle 3 s). */
  public void pollPlayers() {
    Map<String, List<Player>> byServer = new LinkedHashMap<>();
    for (Player p : online.get()) {
      if (state.mapHidden(p.getUsername())) {
        continue;
      }
      p.getCurrentServer().ifPresent(c -> {
        String n = c.getServerInfo().getName();
        if (enabled(n)) {
          byServer.computeIfAbsent(n, k -> new ArrayList<>()).add(p);
        }
      });
    }
    long now = System.currentTimeMillis();
    positions.keySet().removeIf(k -> !byServer.containsKey(k));
    for (Map.Entry<String, List<Player>> e : byServer.entrySet()) {
      ManagedServer s = mgr.get(e.getKey());
      if (s == null || !s.running) {
        continue;
      }
      io.execute(() -> {
        List<String> cmds = new ArrayList<>();
        for (Player p : e.getValue()) {
          cmds.add("data get entity " + p.getUsername() + " Pos");
          cmds.add("data get entity " + p.getUsername() + " Dimension");
        }
        try {
          List<String> out = mgr.access().rcon(s, cmds);
          Map<String, Pos> m = new LinkedHashMap<>();
          for (int i = 0; i < e.getValue().size() && 2 * i + 1 < out.size(); i++) {
            Pos pos = parse(e.getValue().get(i).getUsername(), out.get(2 * i), out.get(2 * i + 1), now);
            if (pos != null) {
              m.put(pos.name(), pos);
            }
          }
          updatePositions(s.name, m);
        } catch (IOException | RuntimeException ex) {
          log.debug("Karte: Positionen auf " + s.name + " nicht abrufbar: " + ex.getMessage());
        }
      });
    }
  }

  /** "Steve has the following entity data: [12.5d, 64.0d, -3.2d]" + "…: \"minecraft:the_nether\"". */
  public static Pos parse(String name, String posOut, String dimOut, long now) {
    String a = posOut == null ? "" : posOut.replaceAll("§.", "");
    Matcher m = POS.matcher(a);
    if (!m.find()) {
      return null;
    }
    String dim = "overworld";
    Matcher dm = DIM.matcher(dimOut == null ? "" : dimOut.replaceAll("§.", ""));
    if (dm.find()) {
      dim = dimId(dm.group(1));
    }
    try {
      return new Pos(name, Double.parseDouble(m.group(1)), Double.parseDouble(m.group(2)), Double.parseDouble(m.group(3)),
          dim, now);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  static String dimId(String key) {
    return switch (key) {
      case "minecraft:overworld" -> "overworld";
      case "minecraft:the_nether" -> "nether";
      case "minecraft:the_end" -> "end";
      default -> key.replace(':', '~').toLowerCase(Locale.ROOT);
    };
  }

  public void updatePositions(String server, Map<String, Pos> m) {
    positions.put(server, m);
  }

  /** Regionen-Liste neu lesen lassen (z. B. nach dem Speichern der Welt). */
  public void refresh(String server) {
    indexes.keySet().removeIf(k -> k.startsWith(server + "/"));
    dims.remove(server);
  }

  List<Pos> players(String server) {
    long now = System.currentTimeMillis();
    Map<String, Pos> m = positions.get(server);
    if (m == null) {
      return List.of();
    }
    List<Pos> out = new ArrayList<>();
    for (Pos p : m.values()) {
      if (now - p.t() < POS_MAX_AGE_MS && !state.mapHidden(p.name())) {
        out.add(p);
      }
    }
    return out;
  }

  // ================================================================ HTTP

  /** Einfache Bremse pro IP (nur öffentlich): Anfragen und Mal-Aufträge pro Minute. */
  private boolean allowed(String ip, boolean renderCost) {
    long minute = System.currentTimeMillis() / 60_000;
    if (minute != rateWindow) {
      rateWindow = minute;
      rate.clear();
    }
    int[] c = rate.computeIfAbsent(ip == null ? "?" : ip, k -> new int[2]);
    synchronized (c) {
      c[0]++;
      if (renderCost) {
        c[1]++;
      }
      return c[0] <= 3000 && c[1] <= 120;
    }
  }

  /** Routen unter /map/… – für das Dashboard und die öffentliche Karte gleich. */
  public WebResponse handle(WebRequest req, boolean isPublic) throws IOException {
    if (!req.method.equals("GET")) {
      return WebResponse.error(405, I18n.tr("livemap.nur_lesen"));
    }
    if (isPublic && !allowed(req.remote, false)) {
      return WebResponse.error(429, I18n.tr("livemap.zu_viele_anfragen_kurz_warten"));
    }
    String p = req.path;
    switch (p) {
      case "/map", "/map/" -> {
        return asset("map.html", "text/html; charset=utf-8");
      }
      case "/map/map.js" -> {
        return asset("map.js", "text/javascript; charset=utf-8");
      }
      case "/map/map.css" -> {
        return asset("map.css", "text/css; charset=utf-8");
      }
      case "/map/api/servers" -> {
        List<Object> list = new ArrayList<>();
        for (ManagedServer s : servers()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("name", s.name);
          m.put("running", s.running);
          m.put("players", players(s.name).size());
          m.put("version", s.version);
          List<Object> ds = new ArrayList<>();
          for (Dim d : dims(s)) {
            ds.add(Map.of("id", d.id(), "label", d.label()));
          }
          m.put("dims", ds);
          list.add(m);
        }
        return WebResponse.json(Map.of("servers", list));
      }
      case "/map/api/regions" -> {
        ManagedServer s = mapServer(req.q("server"));
        Dim d = dim(s, req.q("dim") == null ? "" : req.q("dim"));
        if (d == null) {
          return WebResponse.error(404, I18n.tr("livemap.dimension_nicht_gefunden"));
        }
        List<Object> rs = new ArrayList<>();
        for (Map.Entry<Long, Long> e : regions(s, d).entrySet()) {
          rs.add(List.of((int) (e.getKey() >> 32), (int) (long) e.getKey(), e.getValue() / 1000));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("regions", rs);
        m.put("legacy", legacy(s.name, d.id()));
        m.put("sleeping", !mgr.access().nodeAwake(s));
        return WebResponse.json(m);
      }
      case "/map/api/players" -> {
        ManagedServer s = mapServer(req.q("server"));
        List<Object> list = new ArrayList<>();
        for (Pos pos : players(s.name)) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("name", pos.name());
          m.put("x", Math.round(pos.x() * 10) / 10.0);
          m.put("y", Math.round(pos.y()));
          m.put("z", Math.round(pos.z() * 10) / 10.0);
          m.put("dim", pos.dim());
          list.add(m);
        }
        return WebResponse.json(Map.of("players", list));
      }
      default -> {
        Matcher m = TILE.matcher(p);
        if (!m.matches()) {
          return WebResponse.error(404, I18n.tr("livemap.nicht_gefunden"));
        }
        ManagedServer s = mapServer(m.group(1));
        Dim d = dim(s, m.group(2));
        if (d == null) {
          return WebResponse.error(404, I18n.tr("livemap.dimension_nicht_gefunden"));
        }
        int zoom = Integer.parseInt(m.group(3));
        int x = Integer.parseInt(m.group(4));
        int z = Integer.parseInt(m.group(5));
        if (zoom > 0 || zoom < MIN_ZOOM) {
          return WebResponse.error(404, I18n.tr("livemap.zoom_ausserhalb"));
        }
        if (isPublic && !Files.exists(tilePath(s.name, d.id(), zoom, x, z))
            && !allowed(req.remote + "#r", true)) {
          return WebResponse.error(429, I18n.tr("livemap.zu_viele_kacheln_kurz_warten"));
        }
        byte[] png;
        try {
          png = tile(s, d, zoom, x, z, 25_000);
        } catch (TimeoutException e) {
          WebResponse r = WebResponse.error(503, I18n.tr("livemap.wird_gemalt"));
          r.headers.put("Retry-After", "3");
          return r;
        }
        if (png == null) {
          return WebResponse.error(404, I18n.tr("livemap.keine_kachel"));
        }
        WebResponse r = new WebResponse();
        r.type = "image/png";
        r.body = png;
        // mit ?v=<Version> darf der Browser die Kachel behalten
        r.headers.put("Cache-Control", req.q("v") != null ? "public, max-age=604800, immutable" : "no-cache");
        return r;
      }
    }
  }

  private ManagedServer mapServer(String name) {
    if (name == null || !enabled(name)) {
      throw new UserException(I18n.tr("livemap.fuer_diesen_server_gibt_es"));
    }
    return mgr.get(name);
  }

  private static WebResponse asset(String file, String type) throws IOException {
    try (InputStream in = LiveMap.class.getResourceAsStream("/map/" + file)) {
      if (in == null) {
        return WebResponse.error(404, I18n.tr("livemap.nicht_gefunden"));
      }
      WebResponse r = new WebResponse();
      r.type = type;
      r.body = in.readAllBytes();
      return r;
    }
  }
}
