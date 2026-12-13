package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.monitor.PerformanceMonitor;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ProxmoxClient;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;

/** Kern: legt Server als Docker-Container an, startet/stoppt sie und meldet sie bei Velocity an. */
public final class ServerManager {
  private final ContainerSpecs containers = new ContainerSpecs(this);

  private final HealthWatch health = new HealthWatch(this);

  final UpdateService updater = new UpdateService(this);

  private final ServerMover mover = new ServerMover(this);

  private final ServerAccess access = new ServerAccess(this);

  private final PluginOperations plugins = new PluginOperations(this);

  final WorldOperations worlds = new WorldOperations(this);

  private final ServerScheduler schedules = new ServerScheduler(this);

  private final ConnectionRouter routing = new ConnectionRouter(this);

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

  final ExecutorService executor = Executors.newCachedThreadPool(r -> {
    Thread t = new Thread(r, "mcnet-worker");
    t.setDaemon(true);
    return t;
  });
  final Map<String, ManagedServer> servers = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<RegisteredServer>> pending = new ConcurrentHashMap<>();
  final Map<String, Long> emptySince = new ConcurrentHashMap<>();
  final Set<String> busy = ConcurrentHashMap.newKeySet();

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

  private volatile Path nodesFile;

  /** Liest nodes.properties (weitere Knoten wie das Homelab). */
  private volatile long nodesMtime;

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
      return "Keine nodes.properties.";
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
      throw new UserException("Knoten '" + s.node + "' von " + s.name
          + " ist nicht eingerichtet (nodes.properties).");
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
      throw new UserException("Knoten " + n.name + " ist nicht erreichbar"
          + (n.lastError == null ? "." : ": " + n.lastError));
    }
    synchronized (n) {
      if (n.docker.ping()) {
        markOnline(n);
        return;
      }
      try {
        if (!"running".equals(px.status())) {
          progress.accept("Fahre Knoten " + n.name + " hoch …");
          log.info("Starte Knoten " + n.name + " über Proxmox (" + px.describe() + ")");
          px.start();
        }
      } catch (IOException e) {
        throw new UserException("Proxmox: " + e.getMessage());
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
      throw new UserException("Knoten " + n.name + " ist nach 3 Minuten noch nicht erreichbar.");
    }
  }

  private void markOnline(NodeRegistry.Node n) {
    n.online = true;
    n.poweredOff = false;
    n.lastError = null;
    n.idleSince = 0;
  }

  private boolean nodeOnline(ManagedServer s) {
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
      throw new UserException("Server '" + name + "' gibt es nicht. Siehe /mc list");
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
            emit("✅ Knoten **" + n.name + "** ist wieder erreichbar", null);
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
          emit("⚠️ Knoten **" + n.name + "** ist nicht erreichbar – Server dort sind offline", null);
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
            crashEvent(crashed.name, "⚠️ **" + crashed.name + "** hat sich unerwartet beendet ("
                + (oom ? "zu wenig RAM – vom System beendet" : DiscordBot.md(status)) + ")", tailLogs(crashed));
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
  private synchronized CompletableFuture<RegisteredServer> runPending(String name,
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
        throw new UserException("'" + name + "' startet gerade – bitte kurz warten.");
      }
      if (!busy.add(name)) {
        throw new UserException("Für '" + name + "' läuft schon eine Aktion.");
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

  volatile PluginPacks packs;
  private volatile ModpackCreator modpacks;

  public void setModpacks(ModpackCreator m) {
    this.modpacks = m;
  }

  public ModpackCreator modpacks() {
    return modpacks;
  }

  private volatile GameStats gameStats;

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

  private volatile BackupService backups;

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
        throw new UserException("'" + name + "' startet gerade – bitte kurz warten.");
      }
      if (!busy.add(name)) {
        throw new UserException("Für '" + name + "' läuft schon eine Aktion.");
      }
      try {
        task.run();
      } finally {
        busy.remove(name);
      }
    }, executor);
  }

  // ---------------------------------------------------------------- create / start

  /** Prüft Name, Typ, Version und Optionen sofort (wirft UserException). */
  public void validate(CreateRequest r) {
    if (!NAME.matcher(r.name()).matches()) {
      throw new UserException("Name ungültig: nur a-z, 0-9 und '-', max. 24 Zeichen.");
    }
    if (RESERVED.contains(r.name()) || r.name().equals(cfg.lobbyServer())) {
      throw new UserException("Der Name '" + r.name() + "' ist reserviert.");
    }
    if (servers.containsKey(r.name()) || isPending(r.name())) {
      throw new UserException("'" + r.name() + "' gibt es schon. Beitreten: /mc join " + r.name());
    }
    if (proxy.getServer(r.name()).isPresent()) {
      throw new UserException("Velocity kennt schon einen Server namens '" + r.name() + "'.");
    }
    if (!MinecraftVersions.atLeast(r.version(), r.type().minMajor, r.type().minMinor)) {
      throw new UserException(r.type().id() + " geht hinter Velocity erst ab "
          + r.type().minMajor + "." + r.type().minMinor + " (Modern Forwarding).");
    }
    int ramMb = MinecraftVersions.parseRamMb(r.ram());
    String ramNode = r.options().get("node");
    NodeRegistry.Node rn = ramNode == null ? null : nodes.get(ramNode);
    // auf einem Homelab-Knoten gilt dessen Budget als Obergrenze, sonst maxram
    int ramLimit = rn != null && !rn.local() ? rn.maxRamMb : cfg.maxRamMb();
    if (ramMb < 512 || ramMb > ramLimit) {
      throw new UserException("RAM muss zwischen 512M und " + ramLimit + "M liegen"
          + (rn != null && !rn.local() ? " (Budget von " + rn.name + ")." : "."));
    }
    if (r.type() == ServerType.MODPACK) {
      ModpackInstaller.parse(r.options().get("pack"));
      ModpackInstaller.checkLoader(r.options().get("loader"));
      if ("LATEST".equals(r.version()) || MinecraftVersions.parse(r.version()) == null) {
        throw new UserException("Für Modpacks bitte die Minecraft-Version angeben (z. B. 1.21.1) – "
            + "steht auf der Modpack-Seite.");
      }
    } else if (r.options().containsKey("pack") || r.options().containsKey("loader")) {
      throw new UserException("pack= und loader= gibt es nur beim Typ modpack.");
    }
    if (r.type() == ServerType.NEOFORGE || r.type() == ServerType.FORGE) {
      if ("LATEST".equals(r.version()) || MinecraftVersions.parse(r.version()) == null) {
        throw new UserException("Für " + r.type().id() + " bitte die Minecraft-Version angeben (z. B. 1.21.1).");
      }
    } else if (r.options().containsKey("loaderversion")) {
      throw new UserException("loaderversion= gibt es nur bei neoforge und forge.");
    }
    String channel = r.options().get("channel");
    if (channel != null) {
      if (r.type() != ServerType.PAPER) {
        throw new UserException("channel= gibt es nur beim Typ paper.");
      }
      if (!channel.equals("default") && !channel.equals("experimental")) {
        throw new UserException("channel= muss default oder experimental sein.");
      }
    }
    if (r.type() == ServerType.CUSTOM) {
      String jar = r.options().get("jar");
      if (!"keep".equals(jar)) {
        JarInstaller.check(jar);
      }
      String kind = r.options().get("jarkind");
      if (kind != null && JarInstaller.Kind.of(kind) == null) {
        throw new UserException("jarkind= muss paper, fabric oder direct sein.");
      }
      if (r.options().containsKey("modrinth") && !"fabric".equals(kind)) {
        // Art steht erst nach dem Download fest – Modrinth geht nur bei Fabric zuverlässig
        throw new UserException("modrinth= geht bei eigenen Jars nur zusammen mit jarkind=fabric.");
      }
    } else if (r.options().containsKey("jar") || r.options().containsKey("jarkind")) {
      throw new UserException("jar= und jarkind= gibt es nur beim Typ custom.");
    }
    String pregen = r.options().get("pregen");
    if (pregen != null) {
      int radius;
      try {
        radius = Integer.parseInt(pregen);
      } catch (NumberFormatException e) {
        radius = -1;
      }
      if (radius < 100 || radius > 30000) {
        throw new UserException("pregen= ist der Radius in Blöcken (100–30000), z. B. pregen=2000.");
      }
      if (r.type() == ServerType.CUSTOM && "direct".equals(r.options().get("jarkind"))) {
        throw new UserException("Vorgenerieren geht nicht bei Direktverbindung (Chunky braucht Paper, Fabric oder Forge).");
      }
    }
    String packsOpt = r.options().get("packs");
    if (packsOpt != null) {
      PluginPacks pk = packs;
      for (String id : packsOpt.split(",")) {
        if (pk == null || pk.get(id.strip()) == null) {
          throw new UserException("Unbekanntes Paket '" + id.strip() + "'. Vorhanden: /mc packs");
        }
      }
    }
    String border = r.options().get("border");
    if (border != null) {
      if (!border.equals("true") && !border.equals("false")) {
        throw new UserException("border= muss true oder false sein.");
      }
      if (pregen == null) {
        throw new UserException("border= gibt es nur zusammen mit pregen=<radius>.");
      }
    }
    for (String k : INTERNAL_OPTIONS) {
      if (r.options().containsKey(k)) {
        throw new UserException("Die Option " + k + "= wird automatisch gesetzt.");
      }
    }
    for (Map.Entry<String, String> e : r.options().entrySet()) {
      if (!OPTION_ENV.containsKey(e.getKey()) && !SPECIAL_OPTIONS.contains(e.getKey())) {
        throw new UserException("Unbekannte Option '" + e.getKey() + "'. Möglich: ram, java, "
            + "modrinth, pack, loader, " + String.join(", ", OPTION_ENV.keySet()));
      }
      if (e.getKey().equals("pack") || e.getKey().equals("map") || e.getKey().equals("jar")
          || e.getKey().equals("packs")) {
        continue; // eigenes Format, eigene Prüfung
      }
      if (!OPTION_VALUE.matcher(e.getValue()).matches()) {
        throw new UserException("Ungültiger Wert für " + e.getKey() + ": " + e.getValue());
      }
    }
    if (r.options().containsKey("map")) {
      MapInstaller.check(r.options().get("map"));
    }
    if (r.options().containsKey("template") && (templates == null
        || templates.get(r.options().get("template")) == null)) {
      throw new UserException("Vorlage '" + r.options().get("template") + "' gibt es nicht. /mc template list");
    }
    String nodeName = r.options().get("node");
    if (nodeName != null && !nodeName.equals(NodeRegistry.LOCAL)) {
      NodeRegistry.Node n = nodes.get(nodeName);
      if (n == null) {
        throw new UserException("Knoten '" + nodeName + "' gibt es nicht. /mc nodes");
      }
      if (!n.online && n.proxmox == null) {
        throw new UserException("Knoten '" + nodeName + "' ist gerade nicht erreichbar.");
      }
    }
    String java = r.options().get("java");
    if (java != null && !java.matches("8|11|16|17|21|25")) {
      throw new UserException("java= muss 8, 11, 16, 17, 21 oder 25 sein.");
    }
  }

  public CompletableFuture<RegisteredServer> create(CreateRequest r, Consumer<String> progress) {
    validate(r);
    return runPending(r.name(), () -> doCreate(r, progress));
  }

  private RegisteredServer doCreate(CreateRequest r, Consumer<String> progress) throws IOException {
    ManagedServer s = new ManagedServer(r.name(), r.type(), r.version(), r.ram(), r.owner(),
        System.currentTimeMillis());
    String nodeName = r.options().get("node");
    if (nodeName != null && !nodeName.equals(NodeRegistry.LOCAL)) {
      s.node = nodeName;
    }
    NodeRegistry.Node node = nodeOf(s);
    if (!node.local()) {
      wake(node, progress);
      allocatePorts(s, node);
    }
    checkCapacity(s.name, r.ram(), s.node);
    s.rconPassword = randomHex(16);
    s.options = new LinkedHashMap<>(r.options());
    s.options.remove("node"); // steht als eigenes Label am Container
    String packsOpt = s.options.remove("packs"); // Zustand liegt in state.json
    if (s.type == ServerType.MODPACK) {
      s.pack = r.options().get("pack").trim();
      s.loader = ModpackInstaller.checkLoader(r.options().get("loader"));
    } else if (s.type.isModded()) {
      s.loader = s.type.id();
    }
    if (s.type == ServerType.MODPACK && !s.options.containsKey("packversion")) {
      updater.pinPack(s, progress);
    }
    ServerFiles fs = node.files;
    boolean freshDir = !fs.exists(s.name);
    if (!freshDir) {
      progress.accept("Vorhandener Ordner für '" + s.name + "' gefunden – Welt wird weiterverwendet.");
    }
    // lokal wird direkt im Server-Ordner gearbeitet, für entfernte Knoten in einem Zwischenordner
    Path dir = node.local() ? cfg.serversDir().resolve(s.name) : Files.createTempDirectory("mcnet-stage-");
    String image;
    try {
      Files.createDirectories(dir.resolve("config"));
      if (s.type == ServerType.CUSTOM) {
        installJar(s, node, dir, freshDir, progress);
      }
      image = containers.imageFor(s);
      String tpl = r.options().get("template");
      if (tpl != null && freshDir && templates != null) {
        progress.accept("Übernehme Dateien aus Vorlage " + tpl + " …");
        templates.applyFiles(tpl, dir);
      }
      String map = r.options().get("map");
      if (map != null) {
        try {
          MapInstaller.install(map, dir, progress);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw new UserException("Abgebrochen");
        }
      }
      containers.writeProxyConfig(s, dir);
      if (s.options.containsKey("pregen")) {
        pregen.installChunky(s, dir, progress);
      }
      if (s.type.isModded() && !ContainerSpecs.hasProxyMod(dir) && !ContainerSpecs.hasProxyMod(fs, s.name)) {
        String slug = ModpackInstaller.proxyModSlug(s.loader);
        progress.accept("Lade " + slug + " für " + s.loader + " " + s.version + " …");
        try {
          String file = ModpackInstaller.downloadMod(slug, s.loader, s.version, dir.resolve("mods"));
          log.info(s.name + ": " + file + " installiert");
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw new UserException("Abgebrochen");
        }
      }
      if (!node.local()) {
        if (!freshDir) {
          dropExisting(fs, s.name, dir); // nichts Vorhandenes überschreiben
        }
        progress.accept("Übertrage Dateien zu Knoten " + node.name + " …");
        fs.push(dir, s.name);
      }
      progress.accept("Container wird angelegt (" + image + (node.local() ? "" : " auf " + node.name) + ") …");
      node.docker.create(s.container(), containers.buildSpec(s, image, s.options), image);
    } catch (RuntimeException | IOException e) {
      if (freshDir) {
        try {
          fs.delete(s.name);
        } catch (RuntimeException | IOException ignored) {
          // Aufräumen ist best effort
        }
      }
      throw e;
    } finally {
      if (!node.local()) {
        deleteRecursively(dir);
      }
    }
    servers.put(s.name, s);
    register(s);
    if (packsOpt != null && netState != null) {
      java.util.Set<String> ids = new java.util.TreeSet<>();
      for (String id : packsOpt.split(",")) {
        ids.add(id.strip());
      }
      netState.setServerPacks(s.name, ids);
    }
    String pregenOpt = s.options.get("pregen");
    if (pregenOpt != null && netState != null) {
      netState.setPregen(s.name, new NetworkState.Pregen(Integer.parseInt(pregenOpt),
          "true".equals(s.options.get("border")), false, 0, null));
      progress.accept("Nach dem Start wird die Welt im Radius von " + pregenOpt + " Blöcken vorgeneriert"
          + ("true".equals(s.options.get("border")) ? " (mit Weltgrenze)" : "")
          + " – bis dahin ist der Server gesperrt.");
    }
    log.info(r.owner() + " hat " + s.name + " erstellt (" + s.type.id() + " " + s.version + ", "
        + s.ram + ", " + image + (s.remote() ? ", Knoten " + s.node : "") + ")");
    emit("🆕 **" + s.name + "** wurde von " + DiscordBot.md(r.owner()) + " erstellt ("
        + (s.pack != null ? "Modpack " + DiscordBot.md(s.pack) : s.type.id() + " " + s.version)
        + (s.remote() ? ", " + s.node : "") + ")", null);
    if (s.direct()) {
      progress.accept("Hinweis: " + s.options.getOrDefault("jarsoftware", "Diese Jar")
          + " kann nicht über das Netzwerk laufen – verbinde dich direkt mit " + routing.connectAddress(s)
          + " (Port " + s.publicPort() + "/tcp muss in der Firewall offen sein).");
    }
    progress.accept(s.type.isModded()
        ? "Mod-Server wird installiert – beim ersten Start kann das 5–20 Minuten dauern …"
        : "Server-Software wird geladen und gestartet – beim ersten Start dauert das "
            + "ein bis drei Minuten …");
    return start(s);
  }

  /** Freies Port-Paar (Spiel, RCON) im Bereich des Knotens. */
  void allocatePorts(ManagedServer s, NodeRegistry.Node node) {
    Set<Integer> used = new HashSet<>();
    for (ManagedServer o : servers.values()) {
      if (o.node.equals(node.name)) {
        used.add(o.port);
        used.add(o.rconPort);
      }
    }
    for (int p = node.portFrom; p + 1 <= node.portTo; p += 2) {
      if (!used.contains(p) && !used.contains(p + 1)) {
        s.port = p;
        s.rconPort = p + 1;
        return;
      }
    }
    throw new UserException("Keine freien Ports mehr auf " + node.name + " (" + node.portFrom + "–"
        + node.portTo + ").");
  }

  private volatile Path jarStage = Path.of(System.getProperty("java.io.tmpdir"), "mcnet-jars");

  /** Ordner für hochgeladene Jars (Dashboard), bis der Server erstellt wird. */
  public Path jarStage() {
    return jarStage;
  }

  public void setJarStage(Path p) {
    this.jarStage = p;
  }

  /** Typ custom: Jar holen, erkennen und als server-custom.jar in den Server-Ordner legen. */
  private void installJar(ManagedServer s, NodeRegistry.Node node, Path dir, boolean freshDir,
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
        throw new UserException("Im Ordner liegt keine " + JarInstaller.FILE_NAME + " – jar=https://… angeben.");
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
        throw new UserException(info.software() + "-Jars ohne Proxy-Unterstützung laufen nur auf dem "
            + "Hauptserver (eigener Port fürs Internet).");
      }
      s.options.put("publicport", Integer.toString(allocatePublicPort(s.name)));
    }
    progress.accept("Erkannt: " + info.software() + (info.version() != null ? " " + info.version() : "")
        + " – " + kind.label + ".");
  }

  /** Freier öffentlicher Port für Direkt-Server (MCNET_DIRECT_PORTS). */
  private int allocatePublicPort(String self) {
    Set<Integer> used = new HashSet<>();
    for (ManagedServer o : servers.values()) {
      if (!o.name.equals(self)) {
        used.add(o.publicPort());
      }
    }
    int[] r = cfg.directPortRange();
    for (int p = r[0]; p <= r[1]; p++) {
      if (!used.contains(p)) {
        return p;
      }
    }
    throw new UserException("Keine freien Ports für Direktverbindungen mehr (" + r[0] + "–" + r[1]
        + ", MCNET_DIRECT_PORTS).");
  }

  /** Entfernt aus dem Zwischenordner alle Dateien, die es auf dem Knoten schon gibt. */
  private static void dropExisting(ServerFiles fs, String name, Path stage) throws IOException {
    List<Path> files;
    try (Stream<Path> walk = Files.walk(stage)) {
      files = walk.filter(Files::isRegularFile).toList();
    }
    for (Path f : files) {
      String rel = stage.relativize(f).toString().replace('\\', '/');
      if (fs.exists(name + "/" + rel)) {
        Files.delete(f);
      }
    }
  }

  /** RAM eines laufenden Servers fürs Budget: echter Verbrauch (dynamischer Heap) oder das Limit. */
  private int budgetMb(ManagedServer x) {
    int limit = (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(x.ram)) / 1048576);
    DockerClient.Usage u = x.usage;
    if (cfg.dynamicHeap() && u != null && u.memMb() > 0) {
      return Math.min(limit, Math.max(u.memMb(), MinecraftVersions.initHeapMb(MinecraftVersions.parseRamMb(x.ram))));
    }
    return limit;
  }

  /** Prüft Anzahl laufender Server und freien RAM des Knotens, bevor ein Server startet. */
  private void checkCapacity(String exclude, String ram, String nodeName) {
    sync();
    NodeRegistry.Node node = nodes.get(nodeName);
    int need = cfg.dynamicHeap() ? MinecraftVersions.startNeedMb(MinecraftVersions.parseRamMb(ram))
        : (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(ram)) / 1048576);
    if (node != null && !node.local()) {
      if (!node.online) {
        wake(node, m -> { });
      }
      List<ManagedServer> there = servers.values().stream()
          .filter(x -> x.running && x.node.equals(node.name) && !x.name.equals(exclude)).toList();
      int used = there.stream().mapToInt(this::budgetMb).sum();
      if (used + need > node.maxRamMb) {
        throw new UserException("Auf " + node.name + " ist nicht genug RAM frei: '" + exclude + "' braucht ca. "
            + HostStats.gb(need) + ", belegt " + HostStats.gb(used) + " von " + HostStats.gb(node.maxRamMb)
            + (there.isEmpty() ? "." : " (" + String.join(", ", there.stream().map(x -> x.name).sorted().toList())
                + "). Stoppe dort einen Server oder erhöhe maxram in nodes.properties."));
      }
      return;
    }
    HostStats.Mem mem = HostStats.memory();
    if (mem != null) {
      int reserve = cfg.ramReserveMb();
      if (mem.availableMb() - need < reserve) {
        List<String> running = servers.values().stream().filter(x -> x.running && !x.remote())
            .map(x -> x.name).sorted().toList();
        throw new UserException("Zu wenig freier RAM: '" + exclude + "' braucht ca. "
            + HostStats.gb(need) + ", frei sind " + HostStats.gb(mem.availableMb()) + " (Reserve "
            + HostStats.gb(reserve) + "). " + (running.isEmpty()
                ? "Läuft noch etwas außerhalb von mcnet (z. B. Craftoria)?"
                : "Stoppe einen Server (" + String.join(", ", running) + ") oder nimm weniger ram=."));
      }
    }
    List<String> others = servers.values().stream()
        .filter(x -> x.running && !x.remote() && !x.name.equals(exclude))
        .map(x -> x.name).sorted().toList();
    if (others.size() >= cfg.maxRunning()) {
      throw new UserException("Es laufen schon " + others.size() + " von max. " + cfg.maxRunning()
          + " Servern (" + String.join(", ", others) + "). Stoppe zuerst einen mit /mc stop <name>.");
    }
  }

  public CompletableFuture<RegisteredServer> ensureRunning(String name) {
    ManagedServer s = get(name);
    if (s == null) {
      return CompletableFuture.failedFuture(
          new UserException("Server '" + name + "' gibt es nicht. Siehe /mc list"));
    }
    if (busy.contains(s.name)) {
      return CompletableFuture.failedFuture(
          new UserException("'" + s.name + "' wird gerade gestoppt oder gelöscht."));
    }
    return runPending(s.name, () -> start(s));
  }

  private RegisteredServer start(ManagedServer s) {
    DockerClient docker = dockerOf(s);
    if (s.remote() && !nodeOnline(s)) {
      wake(nodeOf(s), m -> { });
    }
    Map<String, Object> info = docker.inspect(s.container());
    if (info == null) {
      throw new UserException("Container für '" + s.name + "' fehlt. Aufräumen mit /mc delete "
          + s.name + " confirm");
    }
    boolean running = Boolean.TRUE.equals(Json.obj(info.get("State")).get("Running"));
    if (!running) {
      checkCapacity(s.name, s.ram, s.node);
      plugins.syncPacks(s, m -> { });
      if (containers.memoryModeOutdated(info)) {
        // Server von vor 0.17 (fester Heap) bzw. Einstellung geändert: Container mit neuem Speichermodell
        recreateContainer(s, () -> { });
        log.info(s.name + ": Container auf " + (cfg.dynamicHeap() ? "dynamischen" : "festen") + " Heap umgestellt");
      }
      docker.start(s.container());
      log.info("Server " + s.name + " gestartet");
    }
    s.running = true;
    emptySince.put(s.name, System.currentTimeMillis());
    if (s.registered == null) {
      register(s);
    }
    waitUntilReady(s);
    emptySince.put(s.name, System.currentTimeMillis());
    if (!running) {
      applyOps(s);
      applyDirectWhitelist(s);
      emit("🟢 **" + s.name + "** ist online", null);
    }
    if (pregen.pregenActive(s.name)) {
      pregen.startPregen(s); // auch nach einem Neustart mitten im Vorgenerieren
    }
    return s.registered;
  }

  /** Gibt allen Admins aus MCNET_ADMINS OP (per RCON, bei jedem Start – ist idempotent). */
  private void applyOps(ManagedServer s) {
    if (!cfg.autoOp()) {
      return;
    }
    List<String> names = cfg.admins().stream().filter(a -> !a.equals("*")).sorted().toList();
    if (names.isEmpty()) {
      return;
    }
    String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
    if (password == null) {
      log.warn("Kein RCON-Passwort für " + s.name + " gefunden – Admins bekommen kein OP");
      return;
    }
    List<String> cmds = names.stream().map(n -> "op " + n).toList();
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        List<String> out = RconClient.run(rconHost(s), rconPort(s), password, cmds);
        log.info("OP auf " + s.name + ": " + String.join(" | ", out).strip());
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          log.warn("OP auf " + s.name + " fehlgeschlagen: " + e.getMessage());
        } else {
          sleep(2000); // RCON startet manchmal kurz nach dem Server-Ping
        }
      }
    }
  }

  /**
   * Direkt-Server sind nicht durch die Netzwerk-Whitelist geschützt (kein Velocity davor) – ist sie an,
   * wird sie beim Start per RCON übernommen (Whitelist-Namen + Admins).
   */
  private void applyDirectWhitelist(ManagedServer s) {
    NetworkState st = netState;
    if (!s.direct() || st == null || !st.whitelistOn()) {
      return;
    }
    Set<String> names = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    names.addAll(st.whitelistNames());
    cfg.admins().stream().filter(a -> !a.equals("*")).forEach(names::add);
    List<String> cmds = new ArrayList<>();
    for (String n : names) {
      if (n.matches("[A-Za-z0-9_.]{1,16}")) {
        cmds.add("whitelist add " + n);
      }
    }
    cmds.add("whitelist on");
    String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
    if (password == null) {
      return;
    }
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        RconClient.run(rconHost(s), rconPort(s), password, cmds);
        log.info("Whitelist auf " + s.name + " übernommen (" + names.size() + " Namen)");
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          log.warn("Whitelist auf " + s.name + " fehlgeschlagen: " + e.getMessage());
        } else {
          sleep(2000);
        }
      }
    }
  }

  /** OP für einen Spieler auf einem laufenden dynamischen Server (per RCON). */
  public CompletableFuture<String> op(String server, String player) {
    ManagedServer s = require(server);
    return CompletableFuture.supplyAsync(() -> {
      if (!s.running) {
        throw new UserException("'" + s.name + "' läuft gerade nicht – erst starten.");
      }
      String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
      if (password == null) {
        throw new UserException("Kein RCON-Passwort für " + s.name + " gefunden.");
      }
      try {
        return RconClient.run(rconHost(s), rconPort(s), password, List.of("op " + player)).get(0).strip();
      } catch (IOException e) {
        throw new UserException("RCON zu " + s.name + " fehlgeschlagen: " + e.getMessage());
      }
    }, executor);
  }

  /** Fallback für ältere Server: itzg legt das Passwort in /data/.rcon-cli.env ab. */
  String readRconPasswordFile(ManagedServer s) {
    for (String file : List.of(".rcon-cli.env", ".rcon-cli.yaml")) {
      try {
        byte[] b = filesOf(s).read(s.name + "/" + file, 8192);
        if (b == null) {
          continue;
        }
        for (String line : new String(b, StandardCharsets.UTF_8).split("\n")) {
          String l = line.strip();
          if (l.startsWith("password=") || l.startsWith("password:")) {
            String v = l.substring(9).strip();
            if (v.length() >= 2 && (v.startsWith("\"") || v.startsWith("'"))) {
              v = v.substring(1, v.length() - 1);
            }
            return v.isEmpty() ? null : v;
          }
        }
      } catch (IOException | RuntimeException ignored) {
        // Datei fehlt – nächste probieren
      }
    }
    return null;
  }

  private static String randomHex(int bytes) {
    byte[] b = new byte[bytes];
    new java.security.SecureRandom().nextBytes(b);
    StringBuilder sb = new StringBuilder();
    for (byte x : b) {
      sb.append(String.format("%02x", x));
    }
    return sb.toString();
  }

  private static final java.util.regex.Pattern MC_VERSION = java.util.regex.Pattern.compile(
      "(\\d{1,2}\\.\\d{1,2}(?:\\.\\d{1,2})?(?:-(?:pre|rc|snapshot)-?\\d+)?)", java.util.regex.Pattern.CASE_INSENSITIVE);

  /** "Paper 1.21.4" / "1.21.4" / "26.3" → Versionsnummer oder null. */
  public static String parseMcVersion(String pingName) {
    if (pingName == null) {
      return null;
    }
    java.util.regex.Matcher m = MC_VERSION.matcher(pingName);
    return m.find() ? m.group(1) : null;
  }

  /** Merkt sich die echte Minecraft-Version aus einem Ping (für "LATEST"). */
  void noteVersion(ManagedServer s, ServerPing ping) {
    try {
      if (ping != null && ping.getVersion() != null && ping.getVersion().getProtocol() > 0) {
        s.protocol = ping.getVersion().getProtocol();
      }
      String v = ping == null || ping.getVersion() == null ? null : parseMcVersion(ping.getVersion().getName());
      if (v != null && !v.equals(s.mcVersion)) {
        s.mcVersion = v;
        NetworkState ns = netState;
        if (ns != null) {
          ns.setMcVersion(s.name, v);
        }
      }
    } catch (RuntimeException e) {
      // Ping ohne Versionsangabe – egal
    }
  }

  /** Version per Ping nachholen (z. B. für Server, die schon liefen, als mcnet startete). */
  public boolean refreshVersion(ManagedServer s) {
    RegisteredServer r = s.registered;
    if (r == null || !s.running) {
      return false;
    }
    try {
      noteVersion(s, r.ping().get(3, TimeUnit.SECONDS));
    } catch (ExecutionException | TimeoutException | RuntimeException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    return s.mcVersion != null;
  }

  private void waitUntilReady(ManagedServer s) {
    int timeout = s.type.isModded()
        ? Math.max(cfg.startTimeoutSeconds(), 1800) : cfg.startTimeoutSeconds();
    long deadline = System.currentTimeMillis() + timeout * 1000L;
    while (System.currentTimeMillis() < deadline) {
      try {
        noteVersion(s, s.registered.ping().get(4, TimeUnit.SECONDS));
        return; // antwortet auf Server-List-Ping → bereit
      } catch (ExecutionException | TimeoutException e) {
        // noch nicht bereit
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Start abgebrochen");
      }
      Map<String, Object> info = dockerOf(s).inspect(s.container());
      Map<String, Object> state = Json.obj(info == null ? null : info.get("State"));
      if (!Boolean.TRUE.equals(state.get("Running"))) {
        s.running = false;
        Object exit = state.getOrDefault("ExitCode", "?");
        boolean oom = Boolean.TRUE.equals(state.get("OOMKilled"));
        String why = oom ? "zu wenig RAM – mehr ram= geben" : "Exit-Code " + exit;
        crashEvent(s.name, "💥 **" + s.name + "** ist beim Start abgestürzt (" + why + ")", tailLogs(s));
        throw new UserException("'" + s.name + "' ist beim Start abgestürzt (" + why
            + "). Details: /mc logs " + s.name);
      }
      sleep(3000);
    }
    throw new UserException("'" + s.name + "' ist nach " + timeout
        + " s noch nicht erreichbar. Details: /mc logs " + s.name);
  }

  // ---------------------------------------------------------------- stop / delete

  public CompletableFuture<Void> stop(String name, String reason) {
    ManagedServer s = require(name);
    return runBusy(s.name, () -> {
      moveToLobby(s, "'" + s.name + "' wird gestoppt (" + reason + ").");
      dockerOf(s).stop(s.container(), 60);
      s.running = false;
      emptySince.remove(s.name);
      log.info("Server " + s.name + " gestoppt (" + reason + ")");
      emit(reason.contains("leer") ? "💤 **" + s.name + "** schläft (" + reason + ")"
          : "⏹ **" + s.name + "** wurde gestoppt (" + DiscordBot.md(reason) + ")", null);
    });
  }

  public CompletableFuture<Void> delete(String name) {
    ManagedServer s = require(name);
    return runBusy(s.name, () -> {
      moveToLobby(s, "'" + s.name + "' wird gelöscht.");
      DockerClient docker = dockerOf(s);
      docker.stop(s.container(), 30);
      docker.remove(s.container());
      unregister(s);
      servers.remove(s.name);
      if (netState != null) {
        netState.forgetServer(s.name);
      }
      emptySince.remove(s.name);
      try {
        filesOf(s).delete(s.name);
      } catch (IOException e) {
        throw new UserException("Container gelöscht, aber Ordner nicht: " + e.getMessage());
      }
      ModpackCreator mp = modpacks;
      if (mp != null) {
        mp.forget(s.name);
      }
      GameStats gs = gameStats;
      if (gs != null) {
        gs.forget(s.name);
      }
      log.info("Server " + s.name + " gelöscht");
      emit("🗑 **" + s.name + "** wurde gelöscht", null);
    });
  }

  private void moveToLobby(ManagedServer s, String message) {
    if (s.registered == null) {
      return;
    }
    Optional<RegisteredServer> lobby = proxy.getServer(cfg.lobbyServer());
    boolean any = false;
    for (Player p : s.registered.getPlayersConnected()) {
      any = true;
      p.sendRichMessage(Msg.info(Msg.esc(message)));
      lobby.ifPresent(l -> p.createConnectionRequest(l).fireAndForget());
    }
    if (any) {
      sleep(2000);
    }
  }

  public CompletableFuture<String> logs(String name, int lines) {
    ManagedServer s = require(name);
    return CompletableFuture.supplyAsync(() -> dockerOf(s).logs(s.container(), lines), executor);
  }

  // ---------------------------------------------------------------- Velocity hooks

  volatile java.util.function.Supplier<String> addressSupplier = () -> null;
  volatile Templates templates;
  volatile NetworkState netState;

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
  /** Ereignisse für Discord: (Text, optionaler Log-Auszug). */
  private volatile java.util.function.BiConsumer<String, String> events = (a, b) -> { };

  public void setEvents(java.util.function.BiConsumer<String, String> e) {
    this.events = e;
  }

  volatile PerformanceMonitor monitor;

  /** Leistungsüberwachung übernimmt Lag-, RAM-, Platten- und Absturz-Warnungen. */
  public void setMonitor(PerformanceMonitor m) {
    this.monitor = m;
  }

  private void crashEvent(String server, String text, String logs) {
    PerformanceMonitor m = monitor;
    if (m != null) {
      m.event(PerformanceMonitor.Kind.CRASH, server, text, logs);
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

  private String tailLogs(ManagedServer s) {
    try {
      return dockerOf(s).logs(s.container(), 15);
    } catch (RuntimeException e) {
      return null;
    }
  }

  public void setAddressSupplier(java.util.function.Supplier<String> s) {
    this.addressSupplier = s;
  }

  // ---------------------------------------------------------------- Client neuer als die Lobby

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
        stop(s.name, "seit " + cfg.idleMinutes() + " min leer").exceptionally(t -> {
          log.warn("Idle-Stop von " + s.name + " fehlgeschlagen: " + Msg.unwrap(t).getMessage());
          return null;
        });
      }
    }
  }

  // ---------------------------------------------------------------- Zeitpläne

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
    validate(req);
    ServerFiles fs = filesOf(src);
    try {
      if (fs.exists(target)) {
        throw new UserException("Ordner für '" + target + "' gibt es schon.");
      }
    } catch (IOException e) {
      throw new UserException("Knoten nicht erreichbar: " + e.getMessage());
    }
    return runPending(target, () -> {
      progress.accept("Kopiere " + src.name + " → " + target + " …");
      fs.copyServer(src.name, target);
      NetworkState ns = netState;
      if (ns != null) { // Pakete samt der schon hingelegten Dateien übernehmen
        ns.setServerPacks(target, ns.serverPacks(src.name));
        ns.setPackFiles(target, ns.packFiles(src.name));
      }
      return doCreate(req, progress);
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

  // ---------------------------------------------------------------- Dateien (Dashboard)

  // ---------------------------------------------------------------- Strom (Proxmox)

  // ---------------------------------------------------------------- Umzug

  /** Passendes Image für den aktuellen Stand des Servers (Java-Version). */
  // ---------------------------------------------------------------- Vorgenerierung (Chunky)

  // ---------------------------------------------------------------- Updates

  // ---------------------------------------------------------------- Überwachung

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
}
