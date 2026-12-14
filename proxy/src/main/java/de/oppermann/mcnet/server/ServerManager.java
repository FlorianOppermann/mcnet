package de.oppermann.mcnet.server;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.monitor.AlertKind;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;

/** Kern: legt Server als Docker-Container an, startet/stoppt sie und meldet sie bei Velocity an. */
public final class ServerManager {
  private final ServerLifecycle lifecycle = new ServerLifecycle(this);

  final ServerCreator creator = new ServerCreator(this);

  final ContainerSpecs containers = new ContainerSpecs(this);

  private final HealthWatch health = new HealthWatch(this);

  final UpdateService updater = new UpdateService(this);

  private final ServerMover mover = new ServerMover(this);

  private final ServerAccess access = new ServerAccess(this);
  private final GameRules gameRules = new GameRules((s, cmds) -> access.rcon(s, cmds));

  final PluginOperations plugins = new PluginOperations(this);

  final WorldOperations worlds = new WorldOperations(this);

  private final ServerScheduler schedules = new ServerScheduler(this);

  final ConnectionRouter routing = new ConnectionRouter(this);

  final PregenService pregen = new PregenService(this);

  public static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,23}");
  static final Set<String> RESERVED = Set.of("lobby", "hub", "velocity", "docker-proxy", "all");
  public static final Pattern OPTION_VALUE = Pattern.compile("[A-Za-z0-9_.,:\\-]{1,100}");

  /** Erlaubte key=value-Optionen bei /mc create → Umgebungsvariable von itzg/minecraft-server. */
  static final Map<String, String> OPTION_ENV = new LinkedHashMap<>();

  static {
    OPTION_ENV.put("seed", "SEED");
    OPTION_ENV.put("mode", "MODE");
    OPTION_ENV.put("difficulty", "DIFFICULTY");
    OPTION_ENV.put("level", "LEVEL_TYPE");
    OPTION_ENV.put("hardcore", "HARDCORE");
    OPTION_ENV.put("pvp", "PVP");
    OPTION_ENV.put("view", "VIEW_DISTANCE");
    OPTION_ENV.put("maxplayers", "MAX_PLAYERS");
  }

  /** Optionen, die nicht direkt eine Umgebungsvariable sind. */
  static final Set<String> SPECIAL_OPTIONS = Set.of("ram", "java", "modrinth", "pack", "loader",
      "loaderversion", "template", "map", "node", "packversion", "packlabel", "channel", "jar", "jarkind",
      "jarsoftware", "publicport", "pregen", "border", "packs");

  /** Nur intern gesetzt (eigene Jars) – nicht per /mc create. */
  static final Set<String> INTERNAL_OPTIONS = Set.of("publicport");

  public record CreateRequest(String name, ServerType type, String version, String ram, String owner,
                       Map<String, String> options) {
  }

  final ProxyServer proxy;
  final Object plugin;
  final Logger log;
  volatile Settings cfg;
  private final DockerClient docker;
  volatile NodeRegistry nodes;

  /** Hintergrund-Aufgaben behalten die Sprache dessen, der sie ausgelöst hat. */
  final ExecutorService executor = I18n.carrying(Executors.newCachedThreadPool(r -> {
    Thread t = new Thread(r, "mcnet-worker");
    t.setDaemon(true);
    return t;
  }));
  final Map<String, ManagedServer> servers = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<RegisteredServer>> pending = new ConcurrentHashMap<>();
  final Map<String, Long> emptySince = new ConcurrentHashMap<>();
  final Set<String> busy = ConcurrentHashMap.newKeySet();

  private volatile Path nodesFile;

  /** Liest nodes.properties (weitere Knoten wie das Homelab). */
  private volatile long nodesMtime;

  volatile PluginPacks packs;

  volatile ModpackCreator modpacks;

  volatile GameStats gameStats;

  private volatile BackupService backups;

  private volatile Path jarStage = Path.of(System.getProperty("java.io.tmpdir"), "mcnet-jars");

  static final java.util.regex.Pattern MC_VERSION = java.util.regex.Pattern.compile(
      "(\\d{1,2}\\.\\d{1,2}(?:\\.\\d{1,2})?(?:-(?:pre|rc|snapshot)-?\\d+)?)", java.util.regex.Pattern.CASE_INSENSITIVE);

  volatile java.util.function.Supplier<String> addressSupplier = () -> null;

  volatile Templates templates;

  volatile NetworkState netState;

  /** Ereignisse für Discord: (Text, optionaler Log-Auszug). */
  private volatile java.util.function.BiConsumer<String, String> events = (a, b) -> { };

  volatile PerformanceMonitor monitor;

  public ServerManager(ProxyServer proxy, Object plugin, Logger log, Settings cfg) {
    this.proxy = proxy;
    this.plugin = plugin;
    this.log = log;
    this.cfg = cfg;
    this.docker = new DockerClient(cfg.dockerUrl());
    this.nodes = new NodeRegistry(localNode(), null);
  }

  private NodeRegistry.Node localNode() {
    return new NodeRegistry.Node(NodeRegistry.LOCAL, docker, new ServerFiles.Local(cfg.serversDir()), null,
        cfg.hostServersDir(), 0, 0, 0);
  }

  public String loadNodes(Path file) {
    this.nodesFile = file;
    nodesMtime = mtime(file);
    NodeRegistry n = new NodeRegistry(localNode(), file);
    String msg = n.reload();
    this.nodes = n;
    return msg;
  }

  private static long mtime(Path f) {
    try {
      return Files.exists(f) ? Files.getLastModifiedTime(f).toMillis() : 0;
    } catch (IOException e) {
      return 0;
    }
  }

  /** nodes.properties von außen geändert (z. B. "mcnet node add")? Dann neu einlesen. */
  public boolean reloadNodesIfChanged() {
    Path f = nodesFile;
    if (f == null || mtime(f) == nodesMtime) {
      return false;
    }
    log.info("nodes.properties geändert – Knoten: " + reloadNodes());
    return true;
  }

  public String reloadNodes() {
    Path f = nodesFile;
    if (f == null) {
      return I18n.tr("servermanager.keine_nodes_properties");
    }
    String msg = loadNodes(f);
    try {
      sync();
    } catch (RuntimeException e) {
      // egal – nächster Tick
    }
    return msg;
  }

  public NodeRegistry nodes() {
    return nodes;
  }

  public NodeRegistry.Node nodeOf(ManagedServer s) {
    NodeRegistry.Node n = nodes.get(s.node);
    if (n == null) {
      throw new UserException(I18n.tr("servermanager.knoten_von_ist_nicht_eingerichtet", "node", s.node, "name", s.name));
    }
    return n;
  }

  DockerClient dockerOf(ManagedServer s) {
    return nodeOf(s).docker;
  }

  public ServerFiles filesOf(ManagedServer s) {
    NodeRegistry.Node n = nodeOf(s);
    if (!n.local() && !n.online && n.proxmox != null) {
      wake(n, m -> { });
    }
    return n.files;
  }

  /** Knoten über Proxmox hochfahren und warten, bis Docker antwortet (höchstens 3 min). */
  void wake(NodeRegistry.Node n, Consumer<String> progress) {
    if (n.local() || n.online) {
      return;
    }
    ProxmoxClient px = n.proxmox;
    if (px == null) {
      throw new UserException(I18n.tr("servermanager.knoten_ist_nicht_erreichbar", "name", n.name, "value", (n.lastError == null ? "." : ": " + n.lastError)));
    }
    synchronized (n) {
      if (n.docker.ping()) {
        markOnline(n);
        return;
      }
      try {
        if (!"running".equals(px.status())) {
          progress.accept(I18n.tr("servermanager.fahre_knoten_hoch", "name", n.name));
          log.info("Starte Knoten " + n.name + " über Proxmox (" + px.describe() + ")");
          px.start();
        }
      } catch (IOException e) {
        throw new UserException(I18n.tr("servermanager.proxmox", "message", e.getMessage()));
      }
      long deadline = System.currentTimeMillis() + 180_000;
      while (System.currentTimeMillis() < deadline) {
        if (n.docker.ping()) {
          markOnline(n);
          log.info("Knoten " + n.name + " ist bereit");
          return;
        }
        try {
          Thread.sleep(2000);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new UserException("Abgebrochen");
        }
      }
      throw new UserException(I18n.tr("servermanager.knoten_ist_nach_3_minuten", "name", n.name));
    }
  }

  private void markOnline(NodeRegistry.Node n) {
    n.online = true;
    n.poweredOff = false;
    n.lastError = null;
    n.idleSince = 0;
  }

  boolean nodeOnline(ManagedServer s) {
    NodeRegistry.Node n = nodes.get(s.node);
    return n != null && n.online;
  }

  String rconHost(ManagedServer s) {
    return s.remote() ? nodeOf(s).address : s.container();
  }

  int rconPort(ManagedServer s) {
    return s.remote() ? s.rconPort : 25575;
  }

  public Settings settings() {
    return cfg;
  }

  /** Übernimmt im Spiel geänderte Einstellungen (wirken ab sofort). */
  public void applySettings(Settings s) {
    this.cfg = s;
  }

  // ---------------------------------------------------------------- state

  public void init() {
    sync();
    log.info("mcnet bereit: " + servers.size() + " dynamische Server bekannt, max. "
        + cfg.maxRunning() + " gleichzeitig, Idle-Stop nach " + cfg.idleMinutes() + " min");
  }

  public List<ManagedServer> all() {
    return servers.values().stream().sorted(Comparator.comparing(s -> s.name)).toList();
  }

  public ManagedServer get(String name) {
    return name == null ? null : servers.get(name.toLowerCase(Locale.ROOT));
  }

  public boolean isPending(String name) {
    CompletableFuture<RegisteredServer> f = pending.get(name);
    return f != null && !f.isDone();
  }

  public boolean isBusy(String name) {
    return busy.contains(name);
  }

  public ManagedServer require(String name) {
    ManagedServer s = get(name);
    if (s == null) {
      throw new UserException(I18n.tr("servermanager.server_gibt_es_nicht_siehe", "name", name));
    }
    return s;
  }

  /** Gleicht den Zustand mit Docker ab (Docker-Labels sind die Wahrheit). */
  public synchronized void sync() {
    Set<String> seen = new HashSet<>();
    Set<String> offlineNodes = new HashSet<>();
    List<Map.Entry<NodeRegistry.Node, Map<String, Object>>> containers = new ArrayList<>();
    for (NodeRegistry.Node n : nodes.all()) {
      try {
        for (Map<String, Object> c : n.docker.listByLabel(ManagedServer.LABEL_MANAGED + "=true")) {
          containers.add(Map.entry(n, c));
        }
        if (!n.online) {
          log.info("Knoten " + n.name + " ist wieder erreichbar");
          if (!n.poweredOff) {
            emit(I18n.shared(() -> I18n.tr("servermanager.knoten_ist_wieder_erreichbar", "name", n.name)), null);
          }
        }
        n.online = true;
        n.poweredOff = false;
        n.lastError = null;
      } catch (RuntimeException e) {
        if (n.local()) {
          throw e;
        }
        if (n.online && !n.poweredOff) {
          log.warn("Knoten " + n.name + " nicht erreichbar: " + e.getMessage());
          emit(I18n.shared(() -> I18n.tr("servermanager.knoten_ist_nicht_erreichbar_server", "name", n.name)), null);
        }
        n.online = false;
        n.lastError = e.getMessage();
        offlineNodes.add(n.name);
      }
    }
    for (Map.Entry<NodeRegistry.Node, Map<String, Object>> entry : containers) {
      Map<String, Object> c = entry.getValue();
      NodeRegistry.Node node = entry.getKey();
      ManagedServer fresh;
      try {
        fresh = ManagedServer.fromContainer(c);
      } catch (UserException e) {
        log.warn("Container mit unbekanntem Typ ignoriert: " + c.get("Names"));
        continue;
      }
      if (fresh == null || !NAME.matcher(fresh.name).matches()) {
        continue;
      }
      if (!fresh.node.equals(node.name)) {
        continue; // Label passt nicht zum Knoten, auf dem der Container liegt
      }
      if (!seen.add(fresh.name)) {
        log.warn("Server-Name " + fresh.name + " gibt es auf mehreren Knoten – " + node.name + " ignoriert");
        continue;
      }
      ManagedServer known = servers.get(fresh.name);
      if (known == null) {
        NetworkState ns = netState;
        if (ns != null) {
          fresh.mcVersion = ns.mcVersion(fresh.name);
        }
        register(fresh);
        servers.put(fresh.name, fresh);
      } else if (!isPending(known.name) && !busy.contains(known.name)) {
        if (known.running && !fresh.running) {
          // lief, ist jetzt aus, ohne dass wir ihn gestoppt haben → abgestürzt
          String status = String.valueOf(c.getOrDefault("Status", ""));
          ManagedServer crashed = known;
          executor.execute(() -> {
            Map<String, Object> info = dockerOf(crashed).inspect(crashed.container());
            boolean oom = info != null && Boolean.TRUE.equals(Json.obj(info.get("State")).get("OOMKilled"));
            crashEvent(crashed.name, I18n.shared(() -> I18n.tr("servermanager.hat_sich_unerwartet_beendet", "name", crashed.name, "value", (oom ? I18n.tr("servermanager.zu_wenig_ram_vom_system") : DiscordBot.md(status)))), tailLogs(crashed));
          });
          log.warn("Server " + known.name + " hat sich unerwartet beendet: " + status);
        }
        known.running = fresh.running;
      }
    }
    for (ManagedServer s : servers.values()) {
      if (offlineNodes.contains(s.node) && s.running) {
        s.running = false; // Knoten weg → Server gilt als aus, bleibt aber bekannt
      }
    }
    for (String name : new ArrayList<>(servers.keySet())) {
      ManagedServer known = servers.get(name);
      if (known != null && offlineNodes.contains(known.node)) {
        continue;
      }
      if (!seen.contains(name) && !isPending(name) && !busy.contains(name)) {
        ManagedServer gone = servers.remove(name);
        unregister(gone);
        log.info("Server " + name + " existiert in Docker nicht mehr – abgemeldet");
      }
    }
  }

  void register(ManagedServer s) {
    Optional<RegisteredServer> existing = proxy.getServer(s.name);
    if (existing.isPresent()) {
      s.registered = existing.get();
      return;
    }
    // lokal unaufgelöst: Docker-DNS löst den Containernamen erst beim Verbinden auf;
    // entfernte Knoten über ihre Tailscale-IP und den veröffentlichten Port
    InetSocketAddress addr = s.remote()
        ? InetSocketAddress.createUnresolved(nodeOf(s).address, s.port)
        : InetSocketAddress.createUnresolved(s.container(), 25565);
    s.registered = proxy.registerServer(new ServerInfo(s.name, addr));
  }

  void unregister(ManagedServer s) {
    if (s != null && s.registered != null) {
      proxy.unregisterServer(s.registered.getServerInfo());
      s.registered = null;
    }
  }

  // ---------------------------------------------------------------- async plumbing

  /** Führt einen Start/Create pro Server höchstens einmal gleichzeitig aus. */
  synchronized CompletableFuture<RegisteredServer> runPending(String name,
      Callable<RegisteredServer> task) {
    CompletableFuture<RegisteredServer> f = pending.get(name);
    if (f != null && !f.isDone()) {
      return f;
    }
    CompletableFuture<RegisteredServer> nf = new CompletableFuture<>();
    pending.put(name, nf);
    executor.execute(() -> {
      try {
        nf.complete(task.call());
      } catch (Throwable t) {
        nf.completeExceptionally(t);
      }
    });
    return nf;
  }

  /** Wie runBusy, aber mit Ergebnis (für Backups). */
  public <T> CompletableFuture<T> busyCall(String name, Callable<T> task) {
    return CompletableFuture.supplyAsync(() -> {
      if (isPending(name)) {
        throw new UserException(I18n.tr("servermanager.startet_gerade_bitte_kurz_warten", "name", name));
      }
      if (!busy.add(name)) {
        throw new UserException(I18n.tr("servermanager.fuer_laeuft_schon_aktion", "name", name));
      }
      try {
        return task.call();
      } catch (UserException e) {
        throw e;
      } catch (Exception e) {
        throw new UserException(e.getMessage() == null ? e.toString() : e.getMessage());
      } finally {
        busy.remove(name);
      }
    }, executor);
  }

  public void setModpacks(ModpackCreator m) {
    this.modpacks = m;
  }

  public ModpackCreator modpacks() {
    return modpacks;
  }

  public void setGameStats(GameStats g) {
    this.gameStats = g;
  }

  public GameStats gameStats() {
    return gameStats;
  }

  public void setPacks(PluginPacks p) {
    this.packs = p;
  }

  public PluginPacks packs() {
    return packs;
  }

  /** Meldung an Discord/Feed (für andere Klassen). */
  public void event(String text) {
    emit(text, null);
  }

  public void setBackups(BackupService b) {
    this.backups = b;
  }

  public BackupService backups() {
    return backups;
  }

  public NetworkState netState() {
    return netState;
  }

  CompletableFuture<Void> runBusy(String name, Runnable task) {
    return CompletableFuture.runAsync(() -> {
      if (isPending(name)) {
        throw new UserException(I18n.tr("servermanager.startet_gerade_bitte_kurz_warten", "name", name));
      }
      if (!busy.add(name)) {
        throw new UserException(I18n.tr("servermanager.fuer_laeuft_schon_aktion", "name", name));
      }
      try {
        task.run();
      } finally {
        busy.remove(name);
      }
    }, executor);
  }

  // ---------------------------------------------------------------- create / start

  /** Ordner für hochgeladene Jars (Dashboard), bis der Server erstellt wird. */
  public Path jarStage() {
    return jarStage;
  }

  public void setJarStage(Path p) {
    this.jarStage = p;
  }

  /** Typ custom: Jar holen, erkennen und als server-custom.jar in den Server-Ordner legen. */
  void installJar(ManagedServer s, NodeRegistry.Node node, Path dir, boolean freshDir,
      Consumer<String> progress) throws IOException {
    String jar = s.options.get("jar");
    JarInstaller.Kind forced = JarInstaller.Kind.of(s.options.getOrDefault("jarkind", ""));
    JarInstaller.Info info;
    if ("keep".equals(jar)) {
      Path existing = node.local() ? dir.resolve(JarInstaller.FILE_NAME) : null;
      if (existing != null && Files.exists(existing)) {
        info = JarInstaller.inspect(existing);
      } else if (forced != null) {
        info = new JarInstaller.Info(forced, null, s.options.getOrDefault("jarsoftware", "eigene Jar"));
      } else {
        throw new UserException(I18n.tr("servermanager.im_ordner_liegt_keine_jar", "FILE_NAME", JarInstaller.FILE_NAME));
      }
    } else {
      Path src = JarInstaller.fetch(jar, jarStage, progress);
      try {
        info = JarInstaller.inspect(src);
        Files.copy(src, dir.resolve(JarInstaller.FILE_NAME), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(src); // Upload ist verbraucht, Download war temporär
      }
      s.options.put("jar", jar.startsWith("upload:") ? "upload" : jar);
    }
    JarInstaller.Kind kind = forced != null ? forced : info.kind();
    s.options.put("jarkind", kind.id);
    s.options.put("jarsoftware", info.software());
    if (info.version() != null) {
      s.version = info.version();
    }
    if (kind == JarInstaller.Kind.DIRECT) {
      if (!node.local()) {
        throw new UserException(I18n.tr("servermanager.jars_ohne_proxy_unterstuetzung_laufen", "software", info.software()));
      }
      s.options.put("publicport", Integer.toString(creator.allocatePublicPort(s.name)));
    }
    progress.accept(I18n.tr("servermanager.erkannt", "software", info.software(), "value", (info.version() != null ? " " + info.version() : ""), "label", kind.label()));
  }

  // ---------------------------------------------------------------- stop / delete

  // ---------------------------------------------------------------- Velocity hooks

  public void setTemplates(Templates t) {
    this.templates = t;
  }

  public Templates templates() {
    return templates;
  }

  public void setNetworkState(NetworkState s) {
    this.netState = s;
  }

  boolean alwaysOn(String name) {
    NetworkState n = netState;
    return n != null && n.isAlwaysOn(name);
  }

  public void setEvents(java.util.function.BiConsumer<String, String> e) {
    this.events = e;
  }

  /** Leistungsüberwachung übernimmt Lag-, RAM-, Platten- und Absturz-Warnungen. */
  public void setMonitor(PerformanceMonitor m) {
    this.monitor = m;
  }

  void crashEvent(String server, String text, String logs) {
    PerformanceMonitor m = monitor;
    if (m != null) {
      m.alerts().event(AlertKind.CRASH, server, text, logs);
    } else {
      emit(text, logs);
    }
  }

  void emit(String text, String logs) {
    try {
      events.accept(text, logs);
    } catch (RuntimeException ignored) {
      // Discord darf den Betrieb nie stören
    }
  }

  String tailLogs(ManagedServer s) {
    try {
      return dockerOf(s).logs(s.container(), 15);
    } catch (RuntimeException e) {
      return null;
    }
  }

  public void setAddressSupplier(java.util.function.Supplier<String> s) {
    this.addressSupplier = s;
  }

  // ---------------------------------------------------------------- Zeitplan

  /** Alle 30 s: Zustand abgleichen und leere Server schlafen legen. */
  public void idleTick() {
    reloadNodesIfChanged();
    routing.refreshLobbyVersion();
    BackupService bk = backups;
    if (bk != null) {
      try {
        bk.tick();
      } catch (RuntimeException e) {
        log.warn("Backup-Zeitplan: " + e.getMessage());
      }
    }
    try {
      sync();
    } catch (RuntimeException e) {
      log.warn("Abgleich mit Docker fehlgeschlagen: " + e.getMessage());
      return;
    }
    health.collectStats();
    schedules.keepAlwaysOnRunning();
    schedules.checkNightlyRestart();
    health.monitorTick();
    pregen.pregenTick();
    schedules.powerTick();
    if (cfg.idleMinutes() <= 0) {
      return;
    }
    long now = System.currentTimeMillis();
    for (ManagedServer s : servers.values()) {
      if (!s.running || alwaysOn(s.name)) {
        emptySince.remove(s.name);
        continue;
      }
      if (isPending(s.name) || busy.contains(s.name) || s.registered == null) {
        continue;
      }
      if (pregen.pregenActive(s.name) || !s.registered.getPlayersConnected().isEmpty()
          || (s.direct() && routing.directPlayers(s) != 0)) {
        emptySince.remove(s.name);
        continue;
      }
      long since = emptySince.computeIfAbsent(s.name, k -> now);
      if (now - since >= cfg.idleMinutes() * 60_000L) {
        lifecycle.stop(s.name, I18n.tr("servermanager.seit_min_leer", "idleMinutes", cfg.idleMinutes())).exceptionally(t -> {
          log.warn("Idle-Stop von " + s.name + " fehlgeschlagen: " + Msg.unwrap(t).getMessage());
          return null;
        });
      }
    }
  }

  // ---------------------------------------------------------------- Klonen, Zurücksetzen, Map, Plugins

  public int onlinePlayers() {
    return proxy.getAllPlayers().size();
  }

  public java.util.List<Player> onlinePlayerList() {
    java.util.List<Player> l = new java.util.ArrayList<>(proxy.getAllPlayers());
    l.sort(java.util.Comparator.comparing(Player::getUsername, String.CASE_INSENSITIVE_ORDER));
    return l;
  }

  /** Kopiert einen (gestoppten) Server samt Welt unter neuem Namen (auf demselben Knoten). */
  public CompletableFuture<RegisteredServer> cloneServer(String source, String target, String owner,
      Consumer<String> progress) {
    ManagedServer src = worlds.requireStopped(source);
    Map<String, String> opts = new LinkedHashMap<>(src.options);
    opts.remove("map");      // Welt kommt aus der Kopie
    opts.remove("template"); // Dateien ebenso
    opts.remove("pregen");   // Welt ist schon generiert
    opts.remove("border");
    if (src.pack != null) {
      opts.put("pack", src.pack);
    }
    if (src.type == ServerType.MODPACK && src.loader != null) {
      opts.put("loader", src.loader);
    }
    if (src.remote()) {
      opts.put("node", src.node);
    }
    if (src.type == ServerType.CUSTOM) {
      opts.put("jar", "keep"); // Jar kommt mit dem Ordner
      opts.put("jarkind", src.jarKind().id);
      opts.remove("publicport");
    }
    CreateRequest req = new CreateRequest(target, src.type, src.version, src.ram, owner, opts);
    creator.validate(req);
    ServerFiles fs = filesOf(src);
    try {
      if (fs.exists(target)) {
        throw new UserException(I18n.tr("servermanager.ordner_fuer_gibt_es_schon", "target", target));
      }
    } catch (IOException e) {
      throw new UserException(I18n.tr("servermanager.knoten_nicht_erreichbar", "message", e.getMessage()));
    }
    return runPending(target, () -> {
      progress.accept(I18n.tr("servermanager.kopiere", "name", src.name, "target", target));
      fs.copyServer(src.name, target);
      NetworkState ns = netState;
      if (ns != null) { // Pakete samt der schon hingelegten Dateien übernehmen
        ns.setServerPacks(target, ns.serverPacks(src.name));
        ns.setPackFiles(target, ns.packFiles(src.name));
      }
      return creator.doCreate(req, progress);
    });
  }

  /** Container mit geänderten Labels/Optionen neu anlegen (Daten bleiben im Ordner). */
  void recreateContainer(ManagedServer s, Runnable change) {
    DockerClient docker = dockerOf(s);
    Map<String, Object> info = docker.inspect(s.container());
    String image = info == null ? cfg.image() + ":" + MinecraftVersions.javaTag(s.version)
        : String.valueOf(Json.obj(info.get("Config")).get("Image"));
    change.run();
    docker.remove(s.container());
    docker.create(s.container(), containers.buildSpec(s, image, s.options), image);
  }

  // ---------------------------------------------------------------- Herunterfahren

  public void shutdown() {
    if (cfg.stopOnShutdown()) {
      List<CompletableFuture<Void>> stops = new ArrayList<>();
      for (ManagedServer s : servers.values()) {
        if (s.running) {
          stops.add(CompletableFuture.runAsync(() -> dockerOf(s).stop(s.container(), 45), executor));
        }
      }
      if (!stops.isEmpty()) {
        log.info("Stoppe " + stops.size() + " laufende Server …");
        try {
          CompletableFuture.allOf(stops.toArray(CompletableFuture[]::new)).get(75, TimeUnit.SECONDS);
        } catch (Exception e) {
          log.warn("Nicht alle Server sauber gestoppt: " + e);
        }
      }
    }
    executor.shutdownNow();
  }

  // ---------------------------------------------------------------- utils

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  public static void deleteRecursively(Path dir) throws IOException {
    if (!Files.exists(dir)) {
      return;
    }
    try (Stream<Path> walk = Files.walk(dir)) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(p);
      }
    }
  }

  public PregenService pregen() {
    return pregen;
  }

  public ConnectionRouter routing() {
    return routing;
  }

  public ServerScheduler schedules() {
    return schedules;
  }

  public WorldOperations worlds() {
    return worlds;
  }

  public PluginOperations plugins() {
    return plugins;
  }

  /** Hintergrund-Threads von mcnet (tragen die Sprache des Auslösers mit). */
  public ExecutorService executor() {
    return executor;
  }

  /** Spielregeln, Schwierigkeit, Zeit und Wetter laufender Server (RCON). */
  public GameRules gameRules() {
    return gameRules;
  }

  public ServerAccess access() {
    return access;
  }

  public ServerMover mover() {
    return mover;
  }

  public UpdateService updater() {
    return updater;
  }

  HealthWatch health() {
    return health;
  }

  public ContainerSpecs containers() {
    return containers;
  }

  public ServerCreator creator() {
    return creator;
  }

  public ServerLifecycle lifecycle() {
    return lifecycle;
  }
}
