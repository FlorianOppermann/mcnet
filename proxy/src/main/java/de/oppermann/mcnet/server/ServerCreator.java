package de.oppermann.mcnet.server;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.discord.DiscordBot;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Neue Server anlegen: Eingaben prüfen, Knoten und Ports wählen, RAM-Budget einhalten, Dateien und Container
 * vorbereiten.
 */
public final class ServerCreator {

  private final ServerManager mgr;

  ServerCreator(ServerManager mgr) {
    this.mgr = mgr;
  }

  /** Prüft Name, Typ, Version und Optionen sofort (wirft UserException). */
  public void validate(ServerManager.CreateRequest r) {
    if (!ServerManager.NAME.matcher(r.name()).matches()) {
      throw new UserException("Name ungültig: nur a-z, 0-9 und '-', max. 24 Zeichen.");
    }
    if (ServerManager.RESERVED.contains(r.name()) || r.name().equals(mgr.cfg.lobbyServer())) {
      throw new UserException("Der Name '" + r.name() + "' ist reserviert.");
    }
    if (mgr.servers.containsKey(r.name()) || mgr.isPending(r.name())) {
      throw new UserException("'" + r.name() + "' gibt es schon. Beitreten: /mc join " + r.name());
    }
    if (mgr.proxy.getServer(r.name()).isPresent()) {
      throw new UserException("Velocity kennt schon einen Server namens '" + r.name() + "'.");
    }
    if (!MinecraftVersions.atLeast(r.version(), r.type().minMajor, r.type().minMinor)) {
      throw new UserException(r.type().id() + " geht hinter Velocity erst ab "
          + r.type().minMajor + "." + r.type().minMinor + " (Modern Forwarding).");
    }
    int ramMb = MinecraftVersions.parseRamMb(r.ram());
    String ramNode = r.options().get("node");
    NodeRegistry.Node rn = ramNode == null ? null : mgr.nodes.get(ramNode);
    // auf einem Homelab-Knoten gilt dessen Budget als Obergrenze, sonst maxram
    int ramLimit = rn != null && !rn.local() ? rn.maxRamMb : mgr.cfg.maxRamMb();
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
      PluginPacks pk = mgr.packs;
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
    for (String k : ServerManager.INTERNAL_OPTIONS) {
      if (r.options().containsKey(k)) {
        throw new UserException("Die Option " + k + "= wird automatisch gesetzt.");
      }
    }
    for (Map.Entry<String, String> e : r.options().entrySet()) {
      if (!ServerManager.OPTION_ENV.containsKey(e.getKey()) && !ServerManager.SPECIAL_OPTIONS.contains(e.getKey())) {
        throw new UserException("Unbekannte Option '" + e.getKey() + "'. Möglich: ram, java, "
            + "modrinth, pack, loader, " + String.join(", ", ServerManager.OPTION_ENV.keySet()));
      }
      if (e.getKey().equals("pack") || e.getKey().equals("map") || e.getKey().equals("jar")
          || e.getKey().equals("packs")) {
        continue; // eigenes Format, eigene Prüfung
      }
      if (!ServerManager.OPTION_VALUE.matcher(e.getValue()).matches()) {
        throw new UserException("Ungültiger Wert für " + e.getKey() + ": " + e.getValue());
      }
    }
    if (r.options().containsKey("map")) {
      MapInstaller.check(r.options().get("map"));
    }
    if (r.options().containsKey("template") && (mgr.templates == null
        || mgr.templates.get(r.options().get("template")) == null)) {
      throw new UserException("Vorlage '" + r.options().get("template") + "' gibt es nicht. /mc template list");
    }
    String nodeName = r.options().get("node");
    if (nodeName != null && !nodeName.equals(NodeRegistry.LOCAL)) {
      NodeRegistry.Node n = mgr.nodes.get(nodeName);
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

  public CompletableFuture<RegisteredServer> create(ServerManager.CreateRequest r, Consumer<String> progress) {
    validate(r);
    return mgr.runPending(r.name(), () -> doCreate(r, progress));
  }

  RegisteredServer doCreate(ServerManager.CreateRequest r, Consumer<String> progress) throws IOException {
    ManagedServer s = new ManagedServer(r.name(), r.type(), r.version(), r.ram(), r.owner(),
        System.currentTimeMillis());
    String nodeName = r.options().get("node");
    if (nodeName != null && !nodeName.equals(NodeRegistry.LOCAL)) {
      s.node = nodeName;
    }
    NodeRegistry.Node node = mgr.nodeOf(s);
    if (!node.local()) {
      mgr.wake(node, progress);
      allocatePorts(s, node);
    }
    checkCapacity(s.name, r.ram(), s.node);
    s.rconPassword = ServerLifecycle.randomHex(16);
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
      mgr.updater.pinPack(s, progress);
    }
    ServerFiles fs = node.files;
    boolean freshDir = !fs.exists(s.name);
    if (!freshDir) {
      progress.accept("Vorhandener Ordner für '" + s.name + "' gefunden – Welt wird weiterverwendet.");
    }
    // lokal wird direkt im Server-Ordner gearbeitet, für entfernte Knoten in einem Zwischenordner
    Path dir = node.local() ? mgr.cfg.serversDir().resolve(s.name) : Files.createTempDirectory("mcnet-stage-");
    String image;
    try {
      Files.createDirectories(dir.resolve("config"));
      if (s.type == ServerType.CUSTOM) {
        mgr.installJar(s, node, dir, freshDir, progress);
      }
      image = mgr.containers.imageFor(s);
      String tpl = r.options().get("template");
      if (tpl != null && freshDir && mgr.templates != null) {
        progress.accept("Übernehme Dateien aus Vorlage " + tpl + " …");
        mgr.templates.applyFiles(tpl, dir);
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
      mgr.containers.writeProxyConfig(s, dir);
      if (s.options.containsKey("pregen")) {
        mgr.pregen.installChunky(s, dir, progress);
      }
      if (s.type.isModded() && !ContainerSpecs.hasProxyMod(dir) && !ContainerSpecs.hasProxyMod(fs, s.name)) {
        String slug = ModpackInstaller.proxyModSlug(s.loader);
        progress.accept("Lade " + slug + " für " + s.loader + " " + s.version + " …");
        try {
          String file = ModpackInstaller.downloadMod(slug, s.loader, s.version, dir.resolve("mods"));
          mgr.log.info(s.name + ": " + file + " installiert");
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
      node.docker.create(s.container(), mgr.containers.buildSpec(s, image, s.options), image);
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
        ServerManager.deleteRecursively(dir);
      }
    }
    mgr.servers.put(s.name, s);
    mgr.register(s);
    if (packsOpt != null && mgr.netState != null) {
      java.util.Set<String> ids = new java.util.TreeSet<>();
      for (String id : packsOpt.split(",")) {
        ids.add(id.strip());
      }
      mgr.netState.setServerPacks(s.name, ids);
    }
    String pregenOpt = s.options.get("pregen");
    if (pregenOpt != null && mgr.netState != null) {
      mgr.netState.setPregen(s.name, new NetworkState.Pregen(Integer.parseInt(pregenOpt),
          "true".equals(s.options.get("border")), false, 0, null));
      progress.accept("Nach dem Start wird die Welt im Radius von " + pregenOpt + " Blöcken vorgeneriert"
          + ("true".equals(s.options.get("border")) ? " (mit Weltgrenze)" : "")
          + " – bis dahin ist der Server gesperrt.");
    }
    mgr.log.info(r.owner() + " hat " + s.name + " erstellt (" + s.type.id() + " " + s.version + ", "
        + s.ram + ", " + image + (s.remote() ? ", Knoten " + s.node : "") + ")");
    mgr.emit("🆕 **" + s.name + "** wurde von " + DiscordBot.md(r.owner()) + " erstellt ("
        + (s.pack != null ? "Modpack " + DiscordBot.md(s.pack) : s.type.id() + " " + s.version)
        + (s.remote() ? ", " + s.node : "") + ")", null);
    if (s.direct()) {
      progress.accept("Hinweis: " + s.options.getOrDefault("jarsoftware", "Diese Jar")
          + " kann nicht über das Netzwerk laufen – verbinde dich direkt mit " + mgr.routing.connectAddress(s)
          + " (Port " + s.publicPort() + "/tcp muss in der Firewall offen sein).");
    }
    progress.accept(s.type.isModded()
        ? "Mod-Server wird installiert – beim ersten Start kann das 5–20 Minuten dauern …"
        : "Server-Software wird geladen und gestartet – beim ersten Start dauert das "
            + "ein bis drei Minuten …");
    return mgr.lifecycle().start(s);
  }

  /** Freies Port-Paar (Spiel, RCON) im Bereich des Knotens. */
  void allocatePorts(ManagedServer s, NodeRegistry.Node node) {
    Set<Integer> used = new HashSet<>();
    for (ManagedServer o : mgr.servers.values()) {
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

  /** Freier öffentlicher Port für Direkt-Server (MCNET_DIRECT_PORTS). */
  int allocatePublicPort(String self) {
    Set<Integer> used = new HashSet<>();
    for (ManagedServer o : mgr.servers.values()) {
      if (!o.name.equals(self)) {
        used.add(o.publicPort());
      }
    }
    int[] r = mgr.cfg.directPortRange();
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
    if (mgr.cfg.dynamicHeap() && u != null && u.memMb() > 0) {
      return Math.min(limit, Math.max(u.memMb(), MinecraftVersions.initHeapMb(MinecraftVersions.parseRamMb(x.ram))));
    }
    return limit;
  }

  /** Prüft Anzahl laufender Server und freien RAM des Knotens, bevor ein Server startet. */
  void checkCapacity(String exclude, String ram, String nodeName) {
    mgr.sync();
    NodeRegistry.Node node = mgr.nodes.get(nodeName);
    int need = mgr.cfg.dynamicHeap() ? MinecraftVersions.startNeedMb(MinecraftVersions.parseRamMb(ram))
        : (int) (MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(ram)) / 1048576);
    if (node != null && !node.local()) {
      if (!node.online) {
        mgr.wake(node, m -> { });
      }
      List<ManagedServer> there = mgr.servers.values().stream()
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
      int reserve = mgr.cfg.ramReserveMb();
      if (mem.availableMb() - need < reserve) {
        List<String> running = mgr.servers.values().stream().filter(x -> x.running && !x.remote())
            .map(x -> x.name).sorted().toList();
        throw new UserException("Zu wenig freier RAM: '" + exclude + "' braucht ca. "
            + HostStats.gb(need) + ", frei sind " + HostStats.gb(mem.availableMb()) + " (Reserve "
            + HostStats.gb(reserve) + "). " + (running.isEmpty()
                ? "Läuft noch etwas außerhalb von mcnet (z. B. Craftoria)?"
                : "Stoppe einen Server (" + String.join(", ", running) + ") oder nimm weniger ram=."));
      }
    }
    List<String> others = mgr.servers.values().stream()
        .filter(x -> x.running && !x.remote() && !x.name.equals(exclude))
        .map(x -> x.name).sorted().toList();
    if (others.size() >= mgr.cfg.maxRunning()) {
      throw new UserException("Es laufen schon " + others.size() + " von max. " + mgr.cfg.maxRunning()
          + " Servern (" + String.join(", ", others) + "). Stoppe zuerst einen mit /mc stop <name>.");
    }
  }
}
