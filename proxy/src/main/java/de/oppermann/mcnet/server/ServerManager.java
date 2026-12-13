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
import de.oppermann.mcnet.content.PluginBrowser;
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
import de.oppermann.mcnet.util.FileUtils;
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

  private final ProxyServer proxy;
  private final Object plugin;
  private final Logger log;
  private volatile Settings cfg;
  private final DockerClient docker;
  private volatile NodeRegistry nodes;

  private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
    Thread t = new Thread(r, "mcnet-worker");
    t.setDaemon(true);
    return t;
  });
  private final Map<String, ManagedServer> servers = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<RegisteredServer>> pending = new ConcurrentHashMap<>();
  private final Map<String, Long> emptySince = new ConcurrentHashMap<>();
  private final Set<String> busy = ConcurrentHashMap.newKeySet();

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

  private DockerClient dockerOf(ManagedServer s) {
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

  private String rconHost(ManagedServer s) {
    return s.remote() ? nodeOf(s).address : s.container();
  }

  private int rconPort(ManagedServer s) {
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

  private void register(ManagedServer s) {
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

  private void unregister(ManagedServer s) {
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

  private volatile PluginPacks packs;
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

  /**
   * Plugin-Pakete abgleichen (beim Start und nach dem Umschalten). Fehler stoppen den Start nicht –
   * dann läuft der Server eben mit dem bisherigen Stand.
   */
  public PluginPacks.Report syncPacks(ManagedServer s, Consumer<String> progress) {
    PluginPacks pk = packs;
    NetworkState ns = netState;
    if (pk == null || ns == null) {
      return null;
    }
    java.util.Set<String> enabled = ns.serverPacks(s.name);
    Map<String, String> installed = ns.packFiles(s.name);
    if (enabled.isEmpty() && installed.isEmpty()) {
      return null;
    }
    try {
      ServerFiles fs = filesOf(s);
      String gv = s.mcVersion;
      if (gv == null) {
        try {
          gv = PluginBrowser.gameVersion(s, fs);
        } catch (UserException e) {
          if (!"plugin".equals(PluginPacks.platform(s))) {
            throw e;
          }
        }
      }
      PluginPacks.Report r = pk.sync(s, fs, enabled, installed, gv, progress);
      ns.setPackFiles(s.name, installed);
      if (r.changed() || !r.skipped().isEmpty()) {
        log.info(s.name + ": Pakete – " + r.text());
      }
      return r;
    } catch (IOException | RuntimeException e) {
      log.warn(s.name + ": Pakete nicht abgeglichen: " + e.getMessage());
      progress.accept("Pakete nicht abgeglichen: " + e.getMessage());
      return null;
    }
  }

  /** Paket für einen Server an- oder ausschalten und sofort abgleichen (wirkt nach dem nächsten Start). */
  public CompletableFuture<PluginPacks.Report> setPack(String name, String packId, boolean on, Consumer<String> progress) {
    ManagedServer s = require(name);
    PluginPacks pk = packs;
    if (pk == null || pk.get(packId) == null) {
      throw new UserException("Unbekanntes Paket '" + packId + "'. Vorhanden: /mc packs");
    }
    if (on && PluginPacks.platform(s) == null) {
      throw new UserException(s.name + " (" + s.options.getOrDefault("jarsoftware", s.type.id())
          + ") kann keine Plugins oder Mods laden.");
    }
    java.util.Set<String> set = netState.serverPacks(s.name);
    if (on ? !set.add(packId) : !set.remove(packId)) {
      throw new UserException("Paket ist auf " + s.name + " schon " + (on ? "an." : "aus."));
    }
    netState.setServerPacks(s.name, set);
    return busyCall(s.name, () -> {
      PluginPacks.Report r = syncPacks(s, progress);
      return r == null ? new PluginPacks.Report(List.of(), List.of(), List.of(), List.of()) : r;
    });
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

  private CompletableFuture<Void> runBusy(String name, Runnable task) {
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
      pinPack(s, progress);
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
      image = imageFor(s);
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
      writeProxyConfig(s, dir);
      if (s.options.containsKey("pregen")) {
        installChunky(s, dir, progress);
      }
      if (s.type.isModded() && !hasProxyMod(dir) && !hasProxyMod(fs, s.name)) {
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
      node.docker.create(s.container(), buildSpec(s, image, s.options), image);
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
          + " kann nicht über das Netzwerk laufen – verbinde dich direkt mit " + connectAddress(s)
          + " (Port " + s.publicPort() + "/tcp muss in der Firewall offen sein).");
    }
    progress.accept(s.type.isModded()
        ? "Mod-Server wird installiert – beim ersten Start kann das 5–20 Minuten dauern …"
        : "Server-Software wird geladen und gestartet – beim ersten Start dauert das "
            + "ein bis drei Minuten …");
    return start(s);
  }

  /** Freies Port-Paar (Spiel, RCON) im Bereich des Knotens. */
  private void allocatePorts(ManagedServer s, NodeRegistry.Node node) {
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

  public Map<String, Object> buildSpec(ManagedServer s, String image, Map<String, String> options) {
    List<String> env = new ArrayList<>();
    env.add("EULA=TRUE");
    if (s.type == ServerType.MODPACK) {
      ModpackInstaller.Source src = ModpackInstaller.parse(s.pack);
      env.addAll(src.env());
      String pv = options.get("packversion");
      if (pv != null && pv.matches("[A-Za-z0-9]{1,40}")) {
        env.add((src.platform() == ModpackInstaller.Platform.CURSEFORGE ? "CF_FILE_ID=" : "MODRINTH_VERSION=") + pv);
      }
    } else {
      env.add("TYPE=" + s.type.itzgType);
    }
    if (s.type == ServerType.CUSTOM) {
      env.add("CUSTOM_SERVER=/data/" + JarInstaller.FILE_NAME);
    }
    if (s.type == ServerType.PAPER && "experimental".equals(options.get("channel"))) {
      env.add("PAPER_CHANNEL=experimental");
    }
    if (s.type.isModded()) {
      env.add("ALLOW_FLIGHT=TRUE");      // Jetpacks & Co. sonst Kick wegen "Fliegen"
      env.add("MAX_TICK_TIME=-1");       // kein Watchdog-Absturz bei schwerer Weltgenerierung
      String lv = options.get("loaderversion");
      if (lv != null && s.type == ServerType.NEOFORGE) {
        env.add("NEOFORGE_VERSION=" + lv);
      } else if (lv != null && s.type == ServerType.FORGE) {
        env.add("FORGE_VERSION=" + lv);
      }
    }
    env.add("VERSION=" + s.version);
    int heap = MinecraftVersions.parseRamMb(s.ram);
    if (cfg.dynamicHeap()) {
      // klein starten, nach Bedarf wachsen und freien Speicher im Leerlauf ans System zurückgeben
      env.add("INIT_MEMORY=" + MinecraftVersions.initHeapMb(heap) + "M");
      env.add("MAX_MEMORY=" + heap + "M");
      env.add("JVM_XX_OPTS=-XX:+IgnoreUnrecognizedVMOptions -XX:G1PeriodicGCInterval=120000"
          + " -XX:MinHeapFreeRatio=15 -XX:MaxHeapFreeRatio=40");
    } else {
      env.add("MEMORY=" + s.ram);
    }
    // Velocity übernimmt die Authentifizierung – außer bei Direktverbindung
    env.add("ONLINE_MODE=" + (s.direct() ? "TRUE" : "FALSE"));
    env.add("TZ=" + cfg.timezone());
    env.add("MOTD=" + s.name + " (" + s.type.id() + " " + s.version + ")");
    if (s.paperLike()) {
      env.add("USE_AIKAR_FLAGS=TRUE");
    }
    if (s.rconPassword != null) {
      env.add("ENABLE_RCON=TRUE");
      env.add("RCON_PASSWORD=" + s.rconPassword);
    }
    Set<String> modrinth = new LinkedHashSet<>();
    if (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC) {
      modrinth.add("fabric-api");
      modrinth.add("fabricproxy-lite");
    }
    for (Map.Entry<String, String> e : options.entrySet()) {
      String envName = OPTION_ENV.get(e.getKey());
      if (envName != null) {
        String v = e.getKey().equals("level") ? e.getValue().toUpperCase(Locale.ROOT) : e.getValue();
        env.add(envName + "=" + v);
      }
    }
    if (options.containsKey("pregen") && (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC)) {
      // "?" = optional: gibt es Chunky für die Version (noch) nicht, startet der Server trotzdem
      modrinth.add("chunky?");
    }
    String extra = options.get("modrinth");
    if (extra != null) {
      for (String p : extra.split(",")) {
        if (!p.isBlank()) {
          modrinth.add(p.trim());
        }
      }
    }
    if (!modrinth.isEmpty()) {
      env.add("MODRINTH_PROJECTS=" + String.join(",", modrinth));
      env.add("MODRINTH_DOWNLOAD_DEPENDENCIES=required");
      if (s.type == ServerType.CUSTOM) {
        env.add("MODRINTH_LOADER=fabric");
      }
    }

    Map<String, Object> host = new LinkedHashMap<>();
    NodeRegistry.Node node = nodeOf(s);
    host.put("Binds", List.of(node.hostDir + "/" + s.name + ":/data"));
    host.put("Memory", MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)));
    if (node.local()) {
      host.put("NetworkMode", cfg.network());
      if (s.direct() && s.publicPort() > 0) {
        // eigene Jar ohne Proxy-Unterstützung: Spieler kommen direkt über diesen Port
        host.put("PortBindings", Map.of("25565/tcp",
            List.of(Map.of("HostPort", Integer.toString(s.publicPort())))));
      }
    } else {
      // nur auf der Tailscale-IP des Knotens veröffentlichen – nie im Heimnetz/Internet
      host.put("NetworkMode", "bridge");
      host.put("PortBindings", Map.of(
          "25565/tcp", List.of(Map.of("HostIp", node.address, "HostPort", Integer.toString(s.port))),
          "25575/tcp", List.of(Map.of("HostIp", node.address, "HostPort", Integer.toString(s.rconPort)))));
    }
    host.put("RestartPolicy", Map.of("Name", "no"));
    host.put("LogConfig", Map.of("Type", "json-file",
        "Config", Map.of("max-size", "10m", "max-file", "2")));

    Map<String, Object> spec = new LinkedHashMap<>();
    spec.put("Image", image);
    spec.put("Env", env);
    spec.put("Labels", s.labels());
    spec.put("StopTimeout", 60);
    if (!node.local()) {
      spec.put("ExposedPorts", Map.of("25565/tcp", Map.of(), "25575/tcp", Map.of()));
    } else if (s.direct() && s.publicPort() > 0) {
      spec.put("ExposedPorts", Map.of("25565/tcp", Map.of()));
    }
    spec.put("HostConfig", host);
    return spec;
  }

  /** Schreibt die Velocity-Modern-Forwarding-Konfiguration, bevor der Server zum ersten Mal startet. */
  public void writeProxyConfig(ManagedServer s, Path dir) throws IOException {
    if (s.type.isModded()) {
      ModpackInstaller.writeProxyConfig(dir, s.loader, cfg.secret());
      return;
    }
    if (s.direct()) {
      return; // läuft ohne Velocity
    }
    String secret = cfg.secret().replace("'", "''");
    if (s.paperLike()) {
      if (MinecraftVersions.atLeast(s.version, 1, 19)) {
        writeIfAbsent(dir.resolve("config/paper-global.yml"), """
            proxies:
              velocity:
                enabled: true
                online-mode: true
                secret: '%s'
            """.formatted(secret));
      } else {
        writeIfAbsent(dir.resolve("paper.yml"), """
            settings:
              velocity-support:
                enabled: true
                online-mode: true
                secret: '%s'
            """.formatted(secret));
      }
    } else if (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC) {
      writeIfAbsent(dir.resolve("config/FabricProxy-Lite.toml"), """
          hackOnlineMode = true
          hackEarlySend = false
          hackMessageChain = true
          disconnectMessage = "Bitte über das Netzwerk verbinden."
          secret = "%s"
          """.formatted(cfg.secret().replace("\\", "\\\\").replace("\"", "\\\"")));
    }
  }

  private static void writeIfAbsent(Path file, String content) throws IOException {
    if (!Files.exists(file)) {
      Files.createDirectories(file.getParent());
      Files.writeString(file, content, StandardCharsets.UTF_8);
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
      syncPacks(s, m -> { });
      if (memoryModeOutdated(info)) {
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
    if (pregenActive(s.name)) {
      startPregen(s); // auch nach einem Neustart mitten im Vorgenerieren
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
  private String readRconPasswordFile(ManagedServer s) {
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

  /** Spieler will auf einen gestoppten Server (z. B. per /server name) → erst starten. */
  private volatile java.util.function.BiPredicate<Player, String> accessCheck;

  public void setAccessCheck(java.util.function.BiPredicate<Player, String> check) {
    this.accessCheck = check;
  }

  /** Wartung einzelner Server: liefert die Ablehnung (MiniMessage) oder null. */
  private volatile java.util.function.BiFunction<Player, String, String> joinGate = (p, s) -> null;

  public void setJoinGate(java.util.function.BiFunction<Player, String, String> gate) {
    this.joinGate = gate;
  }

  public String joinDenial(Player p, String server) {
    return joinGate.apply(p, server);
  }

  /** Darf der Spieler auf den Server? (private Spieler-Server) */
  public boolean mayJoin(Player p, String server) {
    java.util.function.BiPredicate<Player, String> c = accessCheck;
    return c == null || c.test(p, server);
  }

  public void handlePreConnect(ServerPreConnectEvent e) {
    String name = e.getOriginalServer().getServerInfo().getName();
    ManagedServer s = servers.get(name);
    String gate = s == null ? null : joinDenial(e.getPlayer(), name);
    if (gate != null) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      e.getPlayer().sendRichMessage(gate);
      return;
    }
    if (s != null && !mayJoin(e.getPlayer(), name)) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      e.getPlayer().sendRichMessage(Msg.error("<white>" + name + "</white> ist privat – frag den Besitzer nach einer Einladung."));
      return;
    }
    if (s != null && pregenActive(name)) {
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      if (!s.running && !isPending(name)) {
        connectWhenReady(e.getPlayer(), name, ensureRunning(name)); // weckt ihn, Vorgenerierung läuft weiter
      } else {
        waitForPregen(e.getPlayer(), s);
      }
      return;
    }
    if (s != null && s.direct()) {
      // Velocity kann diese Jar nicht weiterleiten – Spieler verbinden sich selbst
      e.setResult(ServerPreConnectEvent.ServerResult.denied());
      if (s.running && !isPending(name)) {
        sendDirectHint(e.getPlayer(), s, false);
      } else {
        connectWhenReady(e.getPlayer(), name, ensureRunning(name));
      }
      return;
    }
    if (s == null || (s.running && !isPending(name))) {
      return;
    }
    e.setResult(ServerPreConnectEvent.ServerResult.denied());
    connectWhenReady(e.getPlayer(), name, ensureRunning(name));
  }

  /** Hält den Spieler auf dem Laufenden und verbindet ihn, sobald der Server antwortet. */
  public void connectWhenReady(Player p, String name, CompletableFuture<RegisteredServer> f) {
    long t0 = System.currentTimeMillis();
    sendModpackHint(p, get(name));
    p.sendRichMessage(Msg.info("<aqua>" + name + "</aqua> startet – du wirst automatisch verbunden …"));
    ScheduledTask reminder = proxy.getScheduler().buildTask(plugin, () -> {
      if (p.isActive()) {
        long sec = (System.currentTimeMillis() - t0) / 1000;
        p.sendRichMessage(Msg.info("… " + name + " fährt noch hoch (" + sec + " s)"));
      }
    }).delay(20, TimeUnit.SECONDS).repeat(20, TimeUnit.SECONDS).schedule();
    f.whenComplete((rs, err) -> {
      reminder.cancel();
      if (err != null && !Msg.isExpected(err)) {
        log.error("Start von " + name + " fehlgeschlagen", Msg.unwrap(err));
      }
      if (!p.isActive()) {
        return;
      }
      if (err != null) {
        p.sendRichMessage(Msg.error(Msg.describe(err)));
        return;
      }
      ManagedServer ms = get(name);
      if (ms != null && pregenActive(name)) {
        waitForPregen(p, ms);
        return;
      }
      if (ms != null && ms.direct()) {
        sendDirectHint(p, ms, true);
        return;
      }
      p.sendRichMessage(Msg.ok("<aqua>" + name + "</aqua> ist bereit – verbinde …"));
      // kurz warten, damit ViaVersion die Version des frisch gestarteten Servers erkannt hat
      proxy.getScheduler().buildTask(plugin, () -> {
        if (p.isActive()) {
          p.createConnectionRequest(rs).fireAndForget();
        }
      }).delay(Math.max(0, cfg.connectDelaySeconds()), TimeUnit.SECONDS).schedule();
    });
  }

  private volatile java.util.function.Supplier<String> addressSupplier = () -> null;
  private volatile Templates templates;
  private volatile NetworkState netState;

  public void setTemplates(Templates t) {
    this.templates = t;
  }

  public Templates templates() {
    return templates;
  }

  public void setNetworkState(NetworkState s) {
    this.netState = s;
  }

  private boolean alwaysOn(String name) {
    NetworkState n = netState;
    return n != null && n.isAlwaysOn(name);
  }
  /** Ereignisse für Discord: (Text, optionaler Log-Auszug). */
  private volatile java.util.function.BiConsumer<String, String> events = (a, b) -> { };

  public void setEvents(java.util.function.BiConsumer<String, String> e) {
    this.events = e;
  }

  private volatile PerformanceMonitor monitor;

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

  private void emit(String text, String logs) {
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

  /** Adresse, über die man direkt auf diesen Server kommt (Name als erste Subdomain). */
  public String directAddress(String name) {
    String a = addressSupplier.get();
    return name + "." + (a == null ? "<deine-ip>.nip.io" : a);
  }

  /** Adresse für Spieler: bei Direkt-Servern IP:Port, bei Mod-Servern die Subdomain. */
  public String connectAddress(ManagedServer s) {
    if (s.direct()) {
      String a = addressSupplier.get();
      String host = a == null ? "<server-ip>" : a.replaceFirst(":\\d+$", "");
      return host + ":" + s.publicPort();
    }
    return directAddress(s.name);
  }

  /** Direkt-Server: Adresse zum Hinzufügen im Mehrspieler-Menü. */
  void sendDirectHint(Player p, ManagedServer s, boolean ready) {
    String addr = Msg.esc(connectAddress(s));
    p.sendRichMessage(Msg.info((ready ? "<aqua>" + s.name + "</aqua> ist bereit. " : "")
        + "<yellow>" + Msg.esc(s.options.getOrDefault("jarsoftware", "Diese Server-Jar"))
        + "</yellow> läuft ohne Netzwerk-Anbindung – füge im Mehrspieler-Menü "
        + "<click:copy_to_clipboard:'" + addr + "'><white><u>" + addr + "</u></white></click> hinzu "
        + "<gray>(Klick kopiert)</gray>."));
  }

  /** Hinweis, dass Modpack-Server das Pack im Launcher und die Direktadresse brauchen. */
  public void sendModpackHint(Player p, ManagedServer s) {
    if (s != null && s.type.isModded()) {
      String what = s.pack != null ? Msg.esc(s.pack) : "denselben Mods";
      p.sendRichMessage(Msg.info("<yellow>Mod-Server:</yellow> starte einen Client mit <white>" + what
          + "</white> (" + s.loader + " " + s.version + ") und verbinde dich direkt mit "
          + "<white>" + Msg.esc(directAddress(s.name)) + "</white>"));
    }
  }

  /**
   * Wer sich über name.&lt;adresse&gt; verbindet, will direkt auf diesen Server.
   * Liefert den Server oder null (→ Lobby).
   */
  public ManagedServer routeTarget(Player p) {
    String host = p.getVirtualHost().map(InetSocketAddress::getHostString).orElse("");
    int dot = host.indexOf('.');
    if (dot <= 0) {
      return null;
    }
    return servers.get(host.substring(0, dot).toLowerCase(Locale.ROOT));
  }

  /**
   * Beim Login über eine Direktadresse: läuft der Server nicht, wird er gestartet und
   * der Spieler bekommt eine Nachricht (Login muss abgebrochen werden – Start dauert zu lange).
   * Liefert den Ablehnungsgrund oder null, wenn der Login weitergehen darf.
   */
  public String checkDirectLogin(Player p) {
    ManagedServer s = routeTarget(p);
    if (s == null) {
      return null;
    }
    String gate = joinDenial(p, s.name);
    if (gate != null) {
      return s.name + " ist gerade in Wartung. Über die Lobby (" + (addressSupplier.get() == null ? "Hauptadresse"
          : addressSupplier.get()) + ") kommst du auf die anderen Server.";
    }
    if (s.running && !isPending(s.name)) {
      return null;
    }
    if (busy.contains(s.name)) {
      return s.name + " wird gerade gestoppt. Bitte gleich nochmal versuchen.";
    }
    boolean already = isPending(s.name);
    ensureRunning(s.name).exceptionally(t -> {
      log.warn("Start von " + s.name + " (Direktverbindung) fehlgeschlagen: " + Msg.unwrap(t).getMessage());
      return null;
    });
    String wait = s.type.isModded() ? "ein paar Minuten" : "etwa eine Minute";
    return s.name + (already ? " startet noch" : " wird gestartet") + " – verbinde dich in " + wait
        + " nochmal.";
  }

  // ---------------------------------------------------------------- Client neuer als die Lobby

  /** Protokoll/Version der Lobby (alle 30 s per Ping), 0/null = unbekannt. */
  public volatile int lobbyProtocol;
  public volatile String lobbyVersion;
  private final Map<java.util.UUID, String> newerRoute = new ConcurrentHashMap<>();

  void refreshLobbyVersion() {
    try {
      Optional<RegisteredServer> lobby = proxy == null ? Optional.empty() : proxy.getServer(cfg.lobbyServer());
      if (lobby.isEmpty()) {
        return;
      }
      ServerPing p = lobby.get().ping().get(5, TimeUnit.SECONDS);
      if (p != null && p.getVersion() != null && p.getVersion().getProtocol() > 0) {
        lobbyProtocol = p.getVersion().getProtocol();
        lobbyVersion = parseMcVersion(p.getVersion().getName());
      }
    } catch (Exception e) {
      // Lobby gerade nicht erreichbar – alter Stand bleibt
    }
  }

  /**
   * Client ist neuer als die Lobby (z. B. 26.4-Client, Lobby noch 26.3, ViaVersion kann 26.4 noch nicht):
   * passender Server mit genau dieser Version – laufende zuerst, dann die mit den meisten Spielern.
   */
  public ManagedServer newerClientTarget(int clientProtocol, String clientVersion) {
    int lp = lobbyProtocol;
    if (lp <= 0 || clientProtocol <= lp) {
      return null;
    }
    ManagedServer best = null;
    for (ManagedServer s : servers.values()) {
      if (s.direct() || pregenActive(s.name)) {
        continue;
      }
      boolean match = (s.protocol > 0 && s.protocol == clientProtocol)
          || (s.protocol <= 0 && clientVersion != null && clientVersion.equals(s.mcVersion));
      if (!match) {
        continue;
      }
      if (best == null || (s.running && !best.running)
          || (s.running == best.running && playerCount(s) > playerCount(best))) {
        best = s;
      }
    }
    return best;
  }

  private static int playerCount(ManagedServer s) {
    return s.registered == null ? 0 : s.registered.getPlayersConnected().size();
  }

  /**
   * Beim Login: Client neuer als die Lobby → direkt auf einen passenden Server (läuft er nicht,
   * wird er gestartet und der Login mit Hinweis beendet). Liefert den Ablehnungsgrund oder null.
   */
  public String checkNewerClient(Player p) {
    if (routeTarget(p) != null || p.getProtocolVersion() == null) {
      return null;
    }
    String cv = p.getProtocolVersion().getMostRecentSupportedVersion();
    ManagedServer s = newerClientTarget(p.getProtocolVersion().getProtocol(), cv);
    if (s == null || joinDenial(p, s.name) != null) {
      return null; // nichts Passendes – vielleicht klappt es über ViaVersion
    }
    if (s.running && !isPending(s.name)) {
      newerRoute.put(p.getUniqueId(), s.name);
      return null;
    }
    if (busy.contains(s.name)) {
      return s.name + " wird gerade gestoppt. Bitte gleich nochmal versuchen.";
    }
    ensureRunning(s.name).exceptionally(t -> {
      log.warn("Start von " + s.name + " (Client " + cv + ") fehlgeschlagen: " + Msg.unwrap(t).getMessage());
      return null;
    });
    return "Die Lobby läuft noch auf " + (lobbyVersion != null ? lobbyVersion : "einer älteren Version")
        + " – dein Minecraft " + cv + " passt dort nicht. " + s.name + " (" + s.versionLabel()
        + ") wird gestartet – verbinde dich in " + (s.type.isModded() ? "ein paar Minuten" : "etwa einer Minute")
        + " nochmal, dann landest du direkt dort.";
  }

  /** Beim Login gemerkter Server für einen zu neuen Client (einmalig). */
  public ManagedServer takeNewerRoute(Player p) {
    String name = newerRoute.remove(p.getUniqueId());
    ManagedServer s = name == null ? null : servers.get(name);
    if (s == null) {
      return null;
    }
    String lv = lobbyVersion;
    CompletableFuture.delayedExecutor(3, TimeUnit.SECONDS).execute(() -> p.sendRichMessage(Msg.info(
        "Die Lobby läuft noch auf " + Msg.esc(lv != null ? lv : "einer älteren Version")
        + " – deshalb bist du direkt auf <aqua>" + s.name + "</aqua>. Andere Server mit deiner Version: <white>/mc list</white>.")));
    return s;
  }

  /** Alle 30 s: Zustand abgleichen und leere Server schlafen legen. */
  public void idleTick() {
    reloadNodesIfChanged();
    refreshLobbyVersion();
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
    collectStats();
    keepAlwaysOnRunning();
    checkNightlyRestart();
    monitorTick();
    pregenTick();
    powerTick();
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
      if (pregenActive(s.name) || !s.registered.getPlayersConnected().isEmpty()
          || (s.direct() && directPlayers(s) != 0)) {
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

  private final Map<String, Long> alwaysOnFailedAt = new ConcurrentHashMap<>();
  private volatile String lastNightlyRestartDay;

  /** Server mit "immer an" starten, falls sie aus sind (Fehlversuche höchstens alle 10 min). */
  private void keepAlwaysOnRunning() {
    long now = System.currentTimeMillis();
    for (ManagedServer s : servers.values()) {
      if (!alwaysOn(s.name) || s.running || isPending(s.name) || busy.contains(s.name)) {
        continue;
      }
      Long failed = alwaysOnFailedAt.get(s.name);
      if (failed != null && now - failed < 600_000) {
        continue;
      }
      log.info("Starte " + s.name + " (immer an)");
      ensureRunning(s.name).exceptionally(t -> {
        alwaysOnFailedAt.put(s.name, System.currentTimeMillis());
        log.warn("Immer-an-Start von " + s.name + " fehlgeschlagen: " + Msg.unwrap(t).getMessage());
        return null;
      });
    }
  }

  /** 5 Minuten vor der eingestellten Uhrzeit: Countdown und Neustart aller laufenden Server. */
  private void checkNightlyRestart() {
    NetworkState n = netState;
    String t = n == null ? null : n.restartTime();
    if (t == null) {
      return;
    }
    java.time.ZonedDateTime now = java.time.ZonedDateTime.now(java.time.ZoneId.of(cfg.timezone()));
    java.time.LocalTime at = java.time.LocalTime.parse(t);
    java.time.ZonedDateTime target = now.with(at).withSecond(0).withNano(0);
    if (target.isBefore(now)) {
      target = target.plusDays(1); // z. B. 00:02, während es 23:58 ist
    }
    long secs = java.time.Duration.between(now, target).getSeconds();
    String day = target.toLocalDate().toString();
    if (secs > 0 && secs <= 300 && !day.equals(lastNightlyRestartDay)) {
      lastNightlyRestartDay = day;
      for (ManagedServer s : servers.values()) {
        if (s.running && !isPending(s.name) && !busy.contains(s.name)) {
          restart(s.name, (int) secs, "täglicher Neustart").exceptionally(x -> {
            log.warn("Neustart von " + s.name + " fehlgeschlagen: " + Msg.unwrap(x).getMessage());
            return null;
          });
        }
      }
    }
  }

  /** Nachricht an alle Spieler auf einem Server. */
  private void tell(ManagedServer s, String miniMessage) {
    if (s.registered != null) {
      for (Player p : s.registered.getPlayersConnected()) {
        p.sendRichMessage(miniMessage);
      }
    }
  }

  /**
   * Neustart mit Countdown im Chat. Vanilla-Spieler landen kurz in der Lobby und werden
   * danach automatisch zurückgeholt.
   */
  public CompletableFuture<Void> restart(String name, int delaySeconds, String reason) {
    ManagedServer s = require(name);
    if (!s.running) {
      return CompletableFuture.failedFuture(new UserException("'" + s.name + "' läuft nicht."));
    }
    int delay = Math.max(0, Math.min(delaySeconds, 3600));
    CompletableFuture<Void> done = new CompletableFuture<>();
    for (int mark : new int[] {300, 120, 60, 30, 10, 5, 3, 2, 1}) {
      if (mark <= delay) {
        proxy.getScheduler().buildTask(plugin, () -> tell(s, Msg.PREFIX + "<yellow>Neustart ("
            + Msg.esc(reason) + ") in <white>" + (mark >= 60 ? mark / 60 + " min" : mark + " s")
            + "</white>.</yellow>")).delay(delay - mark, TimeUnit.SECONDS).schedule();
      }
    }
    emit("🔄 **" + s.name + "** wird neu gestartet (" + DiscordBot.md(reason) + ")"
        + (delay > 0 ? " in " + delay + " s" : ""), null);
    proxy.getScheduler().buildTask(plugin, () -> {
      List<java.util.UUID> back = new ArrayList<>();
      if (s.registered != null && !s.type.isModded()) {
        for (Player p : s.registered.getPlayersConnected()) {
          back.add(p.getUniqueId());
        }
      }
      stop(s.name, reason).thenCompose(v -> ensureRunning(s.name)).whenComplete((rs, err) -> {
        if (err != null) {
          done.completeExceptionally(err);
          return;
        }
        for (Player p : proxy.getAllPlayers()) {
          if (back.contains(p.getUniqueId())) {
            p.sendRichMessage(Msg.ok(s.name + " ist wieder da – verbinde …"));
            p.createConnectionRequest(rs).fireAndForget();
          }
        }
        done.complete(null);
      });
    }).delay(delay, TimeUnit.SECONDS).schedule();
    return done;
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

  private ManagedServer requireStopped(String name) {
    ManagedServer s = require(name);
    if (s.running || isPending(s.name) || busy.contains(s.name)) {
      throw new UserException("'" + s.name + "' muss dafür gestoppt sein: /mc stop " + s.name);
    }
    return s;
  }

  /** Arbeitsordner für Dateioperationen: lokal der Server-Ordner, sonst ein Zwischenordner. */
  private Path stage(ManagedServer s) throws IOException {
    return s.remote() ? Files.createTempDirectory("mcnet-stage-") : cfg.serversDir().resolve(s.name);
  }

  /** Zwischenordner zum Knoten übertragen und aufräumen (lokal: nichts zu tun). */
  private void commit(ManagedServer s, Path stage) throws IOException {
    if (s.remote()) {
      try {
        filesOf(s).push(stage, s.name);
      } finally {
        deleteRecursively(stage);
      }
    }
  }

  private void discard(ManagedServer s, Path stage) {
    if (s.remote()) {
      try {
        deleteRecursively(stage);
      } catch (IOException ignored) {
        // egal
      }
    }
  }

  /** Vorhandene Welten nach world.old-&lt;zeit&gt; schieben (für entfernte Knoten). */
  private void moveWorldsAside(ManagedServer s) throws IOException {
    ServerFiles fs = filesOf(s);
    long ts = System.currentTimeMillis() / 1000;
    for (ServerFiles.FileInfo f : fs.list(s.name)) {
      if (f.dir() && (f.name().equals("world") || f.name().equals("world_nether")
          || f.name().equals("world_the_end"))) {
        fs.move(s.name + "/" + f.name(), s.name + "/" + f.name() + ".old-" + ts);
      }
    }
  }

  /** Kopiert einen (gestoppten) Server samt Welt unter neuem Namen (auf demselben Knoten). */
  public CompletableFuture<RegisteredServer> cloneServer(String source, String target, String owner,
      Consumer<String> progress) {
    ManagedServer src = requireStopped(source);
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

  /** Welt neu: Map/Vorlage erneut einsetzen oder ganz neu generieren lassen. */
  public CompletableFuture<Void> reset(String name, Consumer<String> progress) {
    ManagedServer s = requireStopped(name);
    return runBusy(s.name, () -> {
      ServerFiles fs = filesOf(s);
      Path stage = null;
      try {
        for (ServerFiles.FileInfo f : fs.list(s.name)) {
          if (f.dir() && (FileUtils.isWorldDir(f.name()) || f.name().startsWith("world.old-"))) {
            fs.delete(s.name + "/" + f.name());
          }
        }
        String map = s.options.get("map");
        String tpl = s.options.get("template");
        Templates t = templates;
        if (map != null) {
          stage = stage(s);
          MapInstaller.install(map, stage, progress);
          commit(s, stage);
        } else if (tpl != null && t != null && t.get(tpl) != null && t.get(tpl).withWorld()) {
          progress.accept("Setze Welt aus Vorlage " + tpl + " ein …");
          stage = stage(s);
          FileUtils.copyTree(t.filesDir(tpl), stage, rel -> {
            String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : rel;
            return FileUtils.isWorldDir(top);
          });
          commit(s, stage);
        } else {
          progress.accept("Welt gelöscht – beim nächsten Start wird eine neue erzeugt"
              + (s.options.containsKey("seed") ? " (gleicher Seed)." : "."));
        }
      } catch (IOException e) {
        if (stage != null) {
          discard(s, stage);
        }
        throw new UserException("Zurücksetzen fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
      emit("♻️ Welt von **" + s.name + "** wurde zurückgesetzt", null);
    });
  }

  /** Neue Map für einen bestehenden (gestoppten) Server; merkt sie sich fürs Zurücksetzen. */
  public CompletableFuture<Void> replaceMap(String name, String url, Consumer<String> progress) {
    ManagedServer s = requireStopped(name);
    String u = MapInstaller.check(url);
    return runBusy(s.name, () -> {
      Path stage = null;
      try {
        if (s.remote()) {
          moveWorldsAside(s);
        }
        stage = stage(s);
        MapInstaller.install(u, stage, progress);
        commit(s, stage);
        stage = null;
        recreateContainer(s, () -> s.options.put("map", u));
      } catch (IOException e) {
        throw new UserException("Map-Wechsel fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
    });
  }

  /** Passt das Speichermodell des Containers (MEMORY= vs. INIT/MAX_MEMORY) nicht mehr zur Einstellung? */
  public boolean memoryModeOutdated(Map<String, Object> info) {
    Object env = info == null ? null : Json.obj(info.get("Config")).get("Env");
    if (!(env instanceof List<?> l) || l.isEmpty()) {
      return false; // unbekannt – nichts anfassen
    }
    boolean fixed = l.stream().anyMatch(e -> String.valueOf(e).startsWith("MEMORY="));
    boolean dynamic = l.stream().anyMatch(e -> String.valueOf(e).startsWith("MAX_MEMORY="));
    return cfg.dynamicHeap() ? fixed && !dynamic : dynamic && !fixed;
  }

  /** Container mit geänderten Labels/Optionen neu anlegen (Daten bleiben im Ordner). */
  private void recreateContainer(ManagedServer s, Runnable change) {
    DockerClient docker = dockerOf(s);
    Map<String, Object> info = docker.inspect(s.container());
    String image = info == null ? cfg.image() + ":" + MinecraftVersions.javaTag(s.version)
        : String.valueOf(Json.obj(info.get("Config")).get("Image"));
    change.run();
    docker.remove(s.container());
    docker.create(s.container(), buildSpec(s, image, s.options), image);
  }

  /** Lädt eine hochgeladene Welt-Zip in einen gestoppten Server (alte Welt → world.old-*). */
  public CompletableFuture<Void> installWorldZip(String name, Path zip) {
    ManagedServer s = requireStopped(name);
    return runBusy(s.name, () -> {
      Path stage = null;
      try {
        if (s.remote()) {
          moveWorldsAside(s);
        }
        stage = stage(s);
        MapInstaller.extractWorld(zip, stage);
        commit(s, stage);
        stage = null;
        if (s.options.containsKey("map")) {
          recreateContainer(s, () -> s.options.remove("map"));
        }
      } catch (IOException e) {
        throw new UserException("Welt-Upload fehlgeschlagen: " + e.getMessage());
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
      emit("🌍 **" + s.name + "** hat eine neue Welt bekommen", null);
    });
  }

  public CompletableFuture<List<PluginBrowser.Hit>> pluginSearch(String name, String query) {
    ManagedServer s = require(name);
    return CompletableFuture.supplyAsync(() -> {
      try {
        return PluginBrowser.search(query, s, PluginBrowser.gameVersion(s, filesOf(s)));
      } catch (IOException e) {
        throw new UserException("Suche fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
    }, executor);
  }

  public CompletableFuture<String> pluginInstall(String name, String slug) {
    ManagedServer s = require(name);
    if (!slug.matches("[A-Za-z0-9_\\-]{1,64}")) {
      throw new UserException("Ungültiger Projektname.");
    }
    return CompletableFuture.supplyAsync(() -> {
      Path stage = null;
      try {
        String version = PluginBrowser.gameVersion(s, filesOf(s));
        stage = stage(s);
        String file = ModpackInstaller.downloadMod(slug, PluginBrowser.loaders(s), version,
            stage.resolve(PluginBrowser.folder(s)));
        commit(s, stage);
        stage = null;
        return file;
      } catch (IOException e) {
        throw new UserException("Installation fehlgeschlagen: " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      } finally {
        if (stage != null) {
          discard(s, stage);
        }
      }
    }, executor);
  }

  public List<String> installedPlugins(String name) {
    ManagedServer s = require(name);
    try {
      return PluginBrowser.installed(filesOf(s), s);
    } catch (IOException e) {
      throw new UserException("Liste nicht lesbar: " + e.getMessage());
    }
  }

  public boolean removePlugin(String name, String file) {
    ManagedServer s = require(name);
    try {
      return PluginBrowser.remove(filesOf(s), s, file);
    } catch (IOException e) {
      throw new UserException("Entfernen fehlgeschlagen: " + e.getMessage());
    }
  }

  /** Dateien eines Servers in eine Vorlage übernehmen. */
  public CompletableFuture<Void> snapshotTemplate(String server, String template, boolean withWorld) {
    ManagedServer s = require(server);
    Templates t = templates;
    if (t == null) {
      throw new UserException("Vorlagen sind nicht verfügbar.");
    }
    return CompletableFuture.runAsync(() -> {
      try {
        t.snapshot(filesOf(s), s.name, template, withWorld);
      } catch (IOException e) {
        throw new UserException("Speichern fehlgeschlagen: " + e.getMessage());
      }
    }, executor);
  }

  // ---------------------------------------------------------------- Dateien (Dashboard)

  private String rel(ManagedServer s, String sub) {
    if (sub == null || sub.isBlank() || sub.equals("/") || sub.equals(".")) {
      return s.name;
    }
    return s.name + "/" + ServerFiles.check(sub);
  }

  public List<ServerFiles.FileInfo> listFiles(String server, String sub) throws IOException {
    ManagedServer s = require(server);
    return filesOf(s).list(rel(s, sub));
  }

  public byte[] readFile(String server, String sub, int max) throws IOException {
    ManagedServer s = require(server);
    return filesOf(s).read(rel(s, sub), max);
  }

  public void writeFile(String server, String sub, java.io.InputStream in, long size) throws IOException {
    ManagedServer s = require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException("Dateiname fehlt.");
    }
    filesOf(s).write(rel(s, sub), in, size);
  }

  public void deleteFile(String server, String sub) throws IOException {
    ManagedServer s = require(server);
    if (sub == null || sub.isBlank()) {
      throw new UserException("Den ganzen Server löschst du mit /mc delete.");
    }
    filesOf(s).delete(rel(s, sub));
  }

  /** Mehrere RCON-Befehle über eine Verbindung (z. B. Spielerpositionen für die Live-Karte). */
  /** Für Tests: RCON ersetzen. */
  public interface RconFn {
    List<String> run(ManagedServer s, List<String> commands) throws IOException;
  }

  public volatile RconFn rconHook;

  public List<String> rcon(ManagedServer s, List<String> commands) throws IOException {
    RconFn hook = rconHook;
    if (hook != null) {
      return hook.run(s, commands);
    }
    String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
    if (password == null) {
      throw new IOException("Kein RCON-Passwort für " + s.name);
    }
    return RconClient.run(rconHost(s), rconPort(s), password, commands);
  }

  /** Ist der Knoten des Servers gerade erreichbar (ohne ihn aufzuwecken)? */
  public boolean nodeAwake(ManagedServer s) {
    NodeRegistry.Node n = nodeOf(s);
    return n.local() || (n.online && !n.poweredOff);
  }

  /** RCON-Befehl (für die Web-Konsole). */
  public CompletableFuture<String> console(String server, String command) {
    ManagedServer s = require(server);
    return CompletableFuture.supplyAsync(() -> {
      if (!s.running) {
        throw new UserException("'" + s.name + "' läuft nicht.");
      }
      String password = s.rconPassword != null ? s.rconPassword : readRconPasswordFile(s);
      if (password == null) {
        throw new UserException("Kein RCON-Passwort für " + s.name + " gefunden.");
      }
      try {
        return RconClient.run(rconHost(s), rconPort(s), password, List.of(command)).get(0);
      } catch (IOException e) {
        throw new UserException("RCON zu " + s.name + " fehlgeschlagen: " + e.getMessage());
      }
    }, executor);
  }

  public CompletableFuture<String> logsAsync(ManagedServer s, int lines) {
    return CompletableFuture.supplyAsync(() -> dockerOf(s).logs(s.container(), lines), executor);
  }

  // ---------------------------------------------------------------- Strom (Proxmox)

  /** Knoten mit Proxmox-Steuerung herunterfahren, wenn dort länger nichts läuft. */
  private void powerTick() {
    long now = System.currentTimeMillis();
    for (NodeRegistry.Node n : nodes.remote()) {
      if (n.proxmox == null || !n.online || n.powerIdleMinutes <= 0) {
        n.idleSince = 0;
        continue;
      }
      boolean active = servers.values().stream().anyMatch(x -> x.node.equals(n.name)
          && (x.running || isPending(x.name) || busy.contains(x.name) || alwaysOn(x.name)));
      if (active) {
        n.idleSince = 0;
        continue;
      }
      if (n.idleSince == 0) {
        n.idleSince = now;
        continue;
      }
      if (now - n.idleSince >= n.powerIdleMinutes * 60_000L) {
        n.idleSince = 0;
        executor.execute(() -> {
          synchronized (n) {
            try {
              n.proxmox.shutdown();
              n.poweredOff = true;
              n.online = false;
              log.info("Knoten " + n.name + " heruntergefahren (seit " + n.powerIdleMinutes
                  + " min kein Server aktiv)");
            } catch (IOException | RuntimeException e) {
              log.warn("Knoten " + n.name + " herunterfahren fehlgeschlagen: " + e.getMessage());
            }
          }
        });
      }
    }
  }

  /** Knoten von Hand hochfahren (/mc nodes wake). */
  public CompletableFuture<Void> wakeNode(String name) {
    NodeRegistry.Node n = nodes.get(name);
    if (n == null || n.local()) {
      throw new UserException("Knoten '" + name + "' gibt es nicht.");
    }
    return CompletableFuture.runAsync(() -> wake(n, m -> { }), executor);
  }

  // ---------------------------------------------------------------- Umzug

  /** Gestoppten Server samt Welt auf einen anderen Knoten verschieben. */
  public CompletableFuture<Void> moveServer(String name, String target, Consumer<String> progress) {
    ManagedServer s = requireStopped(name);
    NodeRegistry.Node from = nodeOf(s);
    NodeRegistry.Node to = nodes.get(target);
    if (to == null) {
      throw new UserException("Knoten '" + target + "' gibt es nicht. /mc nodes");
    }
    if (to.name.equals(from.name)) {
      throw new UserException("'" + s.name + "' liegt schon auf " + to.name + ".");
    }
    if (s.direct() && !to.local()) {
      throw new UserException("Server mit Direktverbindung laufen nur auf dem Hauptserver.");
    }
    if (!to.local()) {
      int need = (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)) / 1048576);
      if (need > to.maxRamMb) {
        throw new UserException("'" + s.name + "' braucht " + HostStats.gb(need) + ", das Budget von "
            + to.name + " ist " + HostStats.gb(to.maxRamMb) + ".");
      }
    }
    return runBusy(s.name, () -> {
      wake(from, progress);
      wake(to, progress);
      Path tmp = null;
      String oldNode = s.node;
      int oldPort = s.port;
      int oldRcon = s.rconPort;
      try {
        if (to.files.exists(s.name)) {
          throw new UserException("Auf " + to.name + " gibt es schon einen Ordner '" + s.name + "'.");
        }
        progress.accept("Kopiere " + s.name + " von " + label(from) + " nach " + label(to) + " …");
        if (from.local()) {
          to.files.push(cfg.serversDir().resolve(s.name), s.name);
        } else if (to.local()) {
          from.files.pull(s.name, cfg.serversDir().resolve(s.name), r -> true);
        } else {
          tmp = Files.createTempDirectory("mcnet-move-");
          from.files.pull(s.name, tmp, r -> true);
          to.files.push(tmp, s.name);
        }
        String image = imageFor(s);
        s.node = to.name;
        if (to.local()) {
          s.port = 0;
          s.rconPort = 0;
        } else {
          allocatePorts(s, to);
        }
        try {
          progress.accept("Lege Container auf " + label(to) + " an …");
          to.docker.create(s.container(), buildSpec(s, image, s.options), image);
        } catch (RuntimeException e) {
          s.node = oldNode;
          s.port = oldPort;
          s.rconPort = oldRcon;
          try {
            to.files.delete(s.name);
          } catch (IOException | RuntimeException ignored) {
            // best effort
          }
          throw e;
        }
        from.docker.remove(s.container());
        from.files.delete(s.name);
        unregister(s);
        register(s);
        log.info(s.name + " umgezogen: " + oldNode + " → " + to.name);
        emit("🚚 **" + s.name + "** ist umgezogen: " + label(from) + " → " + label(to), null);
      } catch (IOException e) {
        throw new UserException("Umzug fehlgeschlagen: " + e.getMessage());
      } finally {
        if (tmp != null) {
          try {
            deleteRecursively(tmp);
          } catch (IOException ignored) {
            // egal
          }
        }
      }
    });
  }

  private static String label(NodeRegistry.Node n) {
    return n.local() ? "Hetzner" : n.name;
  }

  /** Passendes Image für den aktuellen Stand des Servers (Java-Version). */
  // ---------------------------------------------------------------- Vorgenerierung (Chunky)

  static final Pattern CHUNKY_PROGRESS = Pattern.compile(
      "Task (running|finished) for \\S+? Processed: (\\d+) chunks \\(([\\d.,]+)%\\)(?:, ETA: ([\\d:]+))?");
  private final Map<String, Set<java.util.UUID>> pregenWaiters = new ConcurrentHashMap<>();
  private final Map<String, Integer> pregenRetries = new ConcurrentHashMap<>();

  public NetworkState.Pregen pregenOf(String name) {
    NetworkState st = netState;
    return st == null ? null : st.pregen(name);
  }

  /** Läuft für den Server eine Vorgenerierung (dann ist er gesperrt)? */
  public boolean pregenActive(String name) {
    return pregenOf(name) != null;
  }

  /** "42,0 %, noch ca. 0:05:10" bzw. null. */
  public String pregenText(String name) {
    NetworkState.Pregen p = pregenOf(name);
    if (p == null) {
      return null;
    }
    if (!p.started()) {
      return "startet gleich (Radius " + p.radius() + ")";
    }
    return String.format(Locale.GERMANY, "%.1f %%", p.percent())
        + (p.eta() != null ? ", noch ca. " + p.eta() : "") + " (Radius " + p.radius() + ")";
  }

  /** Für Tests ersetzbar: Mod/Plugin von Modrinth laden (gameVersion null = neueste). */
  public interface ModDownload {
    String get(String slug, List<String> loaders, String gameVersion, Path dir) throws IOException, InterruptedException;
  }

  public volatile ModDownload modDownload = ModpackInstaller::downloadMod;

  /** Chunky für Server, bei denen es nicht über MODRINTH_PROJECTS kommt (Mod-Server, eigene Jars). */
  private void installChunky(ManagedServer s, Path dir, Consumer<String> progress) throws IOException {
    if (s.type == ServerType.FABRIC || s.jarKind() == JarInstaller.Kind.FABRIC) {
      return; // kommt per MODRINTH_PROJECTS (optional)
    }
    if (s.direct()) {
      throw new UserException("Vorgenerieren geht nicht bei " + s.options.getOrDefault("jarsoftware", "dieser Jar")
          + " (Direktverbindung) – Chunky braucht Paper, Fabric oder Forge.");
    }
    boolean plugins = s.paperLike();
    boolean concrete = MinecraftVersions.parse(s.version) != null && !"LATEST".equalsIgnoreCase(s.version);
    if (!concrete && !plugins) {
      throw new UserException("Zum Vorgenerieren bitte die Minecraft-Version angeben (z. B. 1.21.4).");
    }
    Path target = dir.resolve(plugins ? "plugins" : "mods");
    try (Stream<Path> l = Files.isDirectory(target) ? Files.list(target) : Stream.empty()) {
      if (l.anyMatch(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("chunky"))) {
        return; // schon da (z. B. im Modpack)
      }
    }
    List<String> loaders = plugins ? List.of("paper", "spigot", "bukkit")
        : List.of(s.loader != null ? s.loader : "neoforge");
    progress.accept("Lade Chunky (Vorgenerierung) für " + String.join("/", loaders) + " " + s.version + " …");
    try {
      String file;
      try {
        file = modDownload.get("chunky", loaders, concrete ? s.version : null, target);
      } catch (UserException noRelease) {
        if (!plugins) {
          // Mods müssen zur Version passen – ohne Chunky wird eben nicht vorgeneriert
          progress.accept("Chunky gibt es für " + s.version + " noch nicht – der Server wird ohne Vorgenerierung erstellt.");
          s.options.remove("pregen");
          s.options.remove("border");
          return;
        }
        // Plugins laufen meist auch auf neueren Versionen (z. B. Paper-Experimental-Builds)
        progress.accept("Chunky ist für " + s.version + " noch nicht freigegeben – nehme die neueste Plugin-Version.");
        file = modDownload.get("chunky", loaders, null, target);
      }
      log.info(s.name + ": " + file + " installiert");
    } catch (InterruptedException ie) {
      Thread.currentThread().interrupt();
      throw new UserException("Abgebrochen");
    }
  }

  /** Spieler wartet in der Lobby, bis die Vorgenerierung fertig ist. */
  void waitForPregen(Player p, ManagedServer s) {
    pregenWaiters.computeIfAbsent(s.name, k -> ConcurrentHashMap.newKeySet()).add(p.getUniqueId());
    p.sendRichMessage(Msg.info("<aqua>" + s.name + "</aqua> generiert gerade die Welt vor – "
        + Msg.esc(String.valueOf(pregenText(s.name))) + ". Du wirst automatisch verbunden, sobald es fertig ist."));
  }

  /** Chunky starten (beim ersten Start mit Weltgrenze; nach Neustarts geht es weiter). */
  private void startPregen(ManagedServer s) {
    NetworkState.Pregen p = pregenOf(s.name);
    if (p == null) {
      return;
    }
    List<String> cmds = new ArrayList<>();
    if (p.border() && !p.started()) {
      cmds.add("worldborder center 0 0");
      cmds.add("worldborder set " + (2 * p.radius()));
    }
    // Chunky überspringt schon generierte Chunks – "start" + "confirm" setzt eine alte Aufgabe fort
    cmds.addAll(List.of("chunky center 0 0", "chunky radius " + p.radius(), "chunky start", "chunky confirm"));
    for (int attempt = 1; attempt <= 5; attempt++) {
      try {
        rcon(s, cmds);
        boolean first = !p.started();
        netState.setPregen(s.name, new NetworkState.Pregen(p.radius(), p.border(), true, p.percent(), p.eta()));
        log.info(s.name + ": Vorgenerierung gestartet (Radius " + p.radius() + ")");
        if (first) {
          emit("⛏️ **" + s.name + "**: Welt wird vorgeneriert (Radius " + p.radius() + " Blöcke)", null);
        }
        return;
      } catch (IOException e) {
        if (attempt == 5) {
          log.warn(s.name + ": Vorgenerierung ließ sich nicht starten: " + e.getMessage());
        } else {
          sleep(2000);
        }
      }
    }
  }

  /** Alle 30 s: Fortschritt holen (RCON, sonst Konsolen-Log), fertig → Server freigeben. */
  public void pregenTick() {
    NetworkState st = netState;
    if (st == null) {
      return;
    }
    for (ManagedServer s : List.copyOf(servers.values())) {
      NetworkState.Pregen p = st.pregen(s.name);
      if (p == null || !s.running || isPending(s.name) || busy.contains(s.name) || s.registered == null) {
        continue;
      }
      if (!p.started()) {
        startPregen(s);
        continue;
      }
      String out;
      try {
        List<String> o = rcon(s, List.of("chunky progress"));
        out = o.isEmpty() ? "" : o.get(0).replaceAll("§.", "");
      } catch (IOException e) {
        continue;
      }
      java.util.regex.Matcher m = CHUNKY_PROGRESS.matcher(out);
      boolean fromRcon = m.find();
      String[] last = fromRcon ? new String[] {m.group(1), m.group(3), m.group(4)} : null;
      if (!fromRcon) {
        try { // Chunky antwortet manchmal nur in die Konsole
          java.util.regex.Matcher lm = CHUNKY_PROGRESS.matcher(dockerOf(s).logs(s.container(), 400).replaceAll("§.", ""));
          while (lm.find()) {
            last = new String[] {lm.group(1), lm.group(3), lm.group(4)};
          }
        } catch (RuntimeException e) {
          // ohne Log bleibt der alte Stand
        }
      }
      String lower = out.toLowerCase(Locale.ROOT);
      // "unknown command": Chunky fehlt – nach ein paar Versuchen gibt mcnet den Server frei
      boolean noTask = lower.contains("no tasks") || lower.contains("keine aufgabe")
          || (last == null && lower.contains("unknown"));
      double pct = p.percent();
      String eta = p.eta();
      boolean finished = false;
      if (last != null) {
        try {
          pct = Double.parseDouble(last[1].replace(',', '.'));
        } catch (NumberFormatException ignored) {
          // alter Wert
        }
        eta = last[2];
        finished = last[0].equals("finished") || pct >= 100;
      }
      if (finished) {
        finishPregen(s, true);
        continue;
      }
      if (noTask) {
        // läuft nicht (mehr), ist aber nicht fertig – neu anstoßen, höchstens ein paar Mal
        int tries = pregenRetries.merge(s.name, 1, Integer::sum);
        if (tries > 4) {
          log.warn(s.name + ": Chunky läuft nicht – Vorgenerierung abgebrochen");
          finishPregen(s, false);
        } else {
          startPregen(s);
        }
        continue;
      }
      if (fromRcon) {
        pregenRetries.remove(s.name);
      }
      st.setPregen(s.name, new NetworkState.Pregen(p.radius(), p.border(), true, pct, eta));
    }
  }

  /** Vorgenerierung beenden: Server freigeben und wartende Spieler verbinden. */
  void finishPregen(ManagedServer s, boolean done) {
    NetworkState.Pregen p = pregenOf(s.name);
    if (p == null) {
      return;
    }
    netState.setPregen(s.name, null);
    pregenRetries.remove(s.name);
    emptySince.put(s.name, System.currentTimeMillis());
    emit(done ? "✅ **" + s.name + "**: Welt vorgeneriert (Radius " + p.radius() + ") – der Server ist offen"
        : "⚠️ **" + s.name + "**: Vorgenerierung abgebrochen – der Server ist offen", null);
    Set<java.util.UUID> waiting = pregenWaiters.remove(s.name);
    if (waiting == null || proxy == null) {
      return;
    }
    for (java.util.UUID id : waiting) {
      proxy.getPlayer(id).ifPresent(pl -> {
        if (pl.isActive() && s.registered != null) {
          pl.sendRichMessage(Msg.ok("<aqua>" + s.name + "</aqua> ist fertig vorgeneriert – verbinde …"));
          pl.createConnectionRequest(s.registered).fireAndForget();
        }
      });
    }
  }

  /** /mc pregen &lt;name&gt; stop: Chunky abbrechen und den Server freigeben. */
  public CompletableFuture<Void> cancelPregen(String name) {
    ManagedServer s = require(name);
    if (!pregenActive(s.name)) {
      throw new UserException("Auf '" + s.name + "' läuft keine Vorgenerierung.");
    }
    return CompletableFuture.runAsync(() -> {
      if (s.running) {
        try {
          rcon(s, List.of("chunky cancel", "chunky confirm"));
        } catch (IOException e) {
          log.warn(s.name + ": chunky cancel fehlgeschlagen: " + e.getMessage());
        }
      }
      finishPregen(s, false);
    }, executor);
  }

  /** Spieler auf einem Direkt-Server (per RCON "list"); -1 = unbekannt, dann nicht schlafen legen. */
  int directPlayers(ManagedServer s) {
    try {
      List<String> out = rcon(s, List.of("list"));
      java.util.regex.Matcher m = Pattern.compile("(\\d+)").matcher(out.isEmpty() ? "" : out.get(0));
      int n = m.find() ? Integer.parseInt(m.group(1)) : -1;
      s.directPlayers = Math.max(0, n);
      return n;
    } catch (IOException | RuntimeException e) {
      return -1;
    }
  }

  String imageFor(ManagedServer s) {
    String java = s.options.get("java");
    return cfg.image() + ":" + (java != null ? "java" + java
        : s.type.isModded() ? ModpackInstaller.javaTag(s.loader, s.version) : MinecraftVersions.javaTag(s.version));
  }

  // ---------------------------------------------------------------- Updates

  private final Map<String, UpdateChecker.Update> updates = new ConcurrentHashMap<>();
  private volatile String cfApiKey;

  public void setCurseForgeKey(String key) {
    this.cfApiKey = key == null || key.isBlank() ? null : key.trim();
  }

  public UpdateChecker.Update updateFor(String name) {
    return updates.get(name);
  }

  /** Neueste Modpack-Version festhalten, damit sie sich nicht von selbst aktualisiert. */
  private void pinPack(ManagedServer s, Consumer<String> progress) {
    try {
      UpdateChecker.PackVersion v = UpdateChecker.fetchPack(ModpackInstaller.parse(s.pack), cfApiKey);
      if (v != null && v.id() != null) {
        s.options.put("packversion", v.id());
        if (v.label() != null) {
          s.options.put("packlabel", v.label().length() > 60 ? v.label().substring(0, 60) : v.label());
        }
        progress.accept("Modpack-Version " + (v.label() == null ? v.id() : v.label()) + " wird festgehalten.");
      }
    } catch (IOException | RuntimeException e) {
      log.info(s.name + ": Pack-Version nicht ermittelbar (" + e.getMessage() + ") – aktualisiert sich selbst");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** Alle Server auf neuere Versionen prüfen (Paper/Purpur/Fabric mit fester Version, Modpacks). */
  public void checkUpdates() {
    Map<ServerType, String> latest = new java.util.EnumMap<>(ServerType.class);
    for (ManagedServer s : List.copyOf(servers.values())) {
      try {
        UpdateChecker.Update u = null;
        if (s.type == ServerType.MODPACK) {
          String pinned = s.options.get("packversion");
          if (pinned != null) {
            UpdateChecker.PackVersion v = UpdateChecker.fetchPack(ModpackInstaller.parse(s.pack), cfApiKey);
            if (v != null && v.id() != null && !v.id().equals(pinned)) {
              u = new UpdateChecker.Update("pack", s.options.getOrDefault("packlabel", pinned), v.label(), v.id());
            }
          }
        } else if ((s.type == ServerType.PAPER || s.type == ServerType.PURPUR || s.type == ServerType.FABRIC)
            && UpdateChecker.RELEASE.matcher(s.version).matches()) {
          String l = latest.get(s.type);
          if (l == null && !latest.containsKey(s.type)) {
            l = UpdateChecker.fetchLatest(s.type);
            latest.put(s.type, l);
          }
          if (l != null && UpdateChecker.compare(l, s.version) > 0) {
            u = new UpdateChecker.Update("version", s.version, l, l);
          }
        }
        if (u == null) {
          updates.remove(s.name);
          continue;
        }
        updates.put(s.name, u);
        if (netState != null && !u.toId().equals(netState.updateNotified(s.name))) {
          netState.setUpdateNotified(s.name, u.toId());
          emit("⬆️ Update für **" + s.name + "**: " + DiscordBot.md(u.from()) + " → " + DiscordBot.md(u.to())
              + " – im Dashboard oder mit /mc update " + s.name, null);
        }
      } catch (IOException | RuntimeException e) {
        log.debug("Update-Prüfung " + s.name + ": " + e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  /** Bekanntes Update einspielen: kurz stoppen, Container neu, wieder starten. */
  public CompletableFuture<Void> applyUpdate(String name, Consumer<String> progress) {
    ManagedServer s = require(name);
    UpdateChecker.Update u = updates.get(s.name);
    if (u == null) {
      throw new UserException("Für '" + s.name + "' ist kein Update bekannt. /mc updates prüft neu.");
    }
    boolean wasRunning = s.running;
    CompletableFuture<Void> stopped = wasRunning ? stop(s.name, "Update auf " + u.to()) : CompletableFuture.completedFuture(null);
    return stopped.thenCompose(v -> runBusy(s.name, () -> {
      progress.accept("Aktualisiere " + s.name + ": " + u.from() + " → " + u.to() + " …");
      DockerClient docker = dockerOf(s);
      if (u.kind().equals("version")) {
        s.version = u.toId();
      } else {
        s.options.put("packversion", u.toId());
        s.options.put("packlabel", u.to() == null ? u.toId() : u.to());
      }
      String image = imageFor(s);
      docker.remove(s.container());
      docker.create(s.container(), buildSpec(s, image, s.options), image);
      updates.remove(s.name);
      emit("⬆️ **" + s.name + "** aktualisiert: " + DiscordBot.md(u.from()) + " → " + DiscordBot.md(u.to()), null);
    })).thenCompose(v -> wasRunning ? ensureRunning(s.name).thenApply(x -> (Void) null)
        : CompletableFuture.completedFuture(null));
  }

  // ---------------------------------------------------------------- Überwachung

  private int tick;
  private final Map<String, Integer> lowTps = new ConcurrentHashMap<>();
  private final Set<String> tpsAlerted = ConcurrentHashMap.newKeySet();
  private final Map<String, Long> alertAt = new ConcurrentHashMap<>();

  private void monitorTick() {
    tick++;
    if (tick % 2 == 0 && monitor == null) {
      checkTps(); // ohne Leistungsüberwachung (Tests): einfache TPS-Warnung wie früher
    }
    if (tick % 20 == 1) {
      executor.execute(this::checkDisks);
    }
    if (tick % 720 == 4) {
      executor.execute(this::checkUpdates);
    }
  }

  private boolean cooldown(String key, long ms) {
    long now = System.currentTimeMillis();
    Long last = alertAt.get(key);
    if (last != null && now - last < ms) {
      return false;
    }
    alertAt.put(key, now);
    return true;
  }

  private void checkTps() {
    for (ManagedServer s : servers.values()) {
      String cmd = UpdateChecker.tpsCommand(s);
      if (!s.running || cmd == null || isPending(s.name) || busy.contains(s.name) || s.rconPassword == null) {
        s.tps = null;
        continue;
      }
      executor.execute(() -> {
        Double tps;
        try {
          tps = UpdateChecker.parseTps(RconClient.run(rconHost(s), rconPort(s), s.rconPassword, List.of(cmd)).get(0));
        } catch (IOException | RuntimeException e) {
          return;
        }
        s.tps = tps;
        if (tps == null) {
          return;
        }
        String t = String.format(Locale.GERMANY, "%.1f", tps);
        if (tps < 15) {
          int n = lowTps.merge(s.name, 1, Integer::sum);
          if (n >= 3 && cooldown("tps:" + s.name, 30 * 60_000L)) {
            tpsAlerted.add(s.name);
            emit("🐢 **" + s.name + "** laggt: TPS " + t + " (seit " + n + " Messungen unter 15)", null);
          }
        } else {
          lowTps.remove(s.name);
          if (tps >= 18 && tpsAlerted.remove(s.name)) {
            emit("✅ **" + s.name + "** läuft wieder flüssig (TPS " + t + ")", null);
          }
        }
      });
    }
  }

  private void checkDisks() {
    for (NodeRegistry.Node n : nodes.all()) {
      if (!n.online) {
        continue;
      }
      try {
        int pct = n.files.diskPercent();
        n.diskPercent = pct;
        if (monitor == null && pct >= 90 && cooldown("disk:" + n.name, 6 * 3600_000L)) {
          emit("💾 Platte auf **" + label(n) + "** ist zu " + pct + " % voll", null);
        }
      } catch (IOException | RuntimeException e) {
        log.debug("Plattenplatz " + n.name + ": " + e.getMessage());
      }
    }
  }

  /** RAM/CPU aller laufenden Server messen (asynchron, alle 30 s). */
  void collectStats() {
    for (ManagedServer s : servers.values()) {
      if (!s.running) {
        s.usage = null;
        continue;
      }
      executor.execute(() -> {
        try {
          s.usage = dockerOf(s).stats(s.container());
        } catch (RuntimeException e) {
          s.usage = null;
        }
      });
    }
  }

  /** "RAM 3,1/7,5 GB · CPU 40 %" oder leer. */
  public static String usageText(ManagedServer s) {
    DockerClient.Usage u = s.usage;
    if (!s.running || u == null) {
      return "";
    }
    return "RAM " + HostStats.gb(u.memMb()).replace(" GB", "") + "/" + HostStats.gb(u.limitMb())
        + " · CPU " + Math.round(u.cpuPercent()) + " %";
  }

  private static boolean hasProxyMod(ServerFiles fs, String name) {
    try {
      return fs.list(name + "/mods").stream().anyMatch(f -> isProxyMod(f.name()));
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  private static boolean isProxyMod(String fileName) {
    String n = fileName.toLowerCase(Locale.ROOT);
    return n.contains("proxy-compatible-forge") || n.contains("proxycompatibleforge")
        || n.startsWith("pcf") || n.contains("fabricproxy-lite");
  }

  private static boolean hasProxyMod(Path dir) {
    try (Stream<Path> files = Files.list(dir.resolve("mods"))) {
      return files.anyMatch(f -> {
        String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
        return n.contains("proxy-compatible-forge") || n.contains("proxycompatibleforge")
            || n.startsWith("pcf") || n.contains("fabricproxy-lite");
      });
    } catch (IOException e) {
      return false;
    }
  }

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

  private static void sleep(long ms) {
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
}
