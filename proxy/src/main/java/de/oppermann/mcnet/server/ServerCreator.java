package de.oppermann.mcnet.server;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.I18n;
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
      throw new UserException(I18n.tr("servercreator.name_ungueltig_nur_a_z"));
    }
    if (ServerManager.RESERVED.contains(r.name()) || r.name().equals(mgr.cfg.lobbyServer())) {
      throw new UserException(I18n.tr("servercreator.name_ist_reserviert", "r", r.name()));
    }
    if (mgr.servers.containsKey(r.name()) || mgr.isPending(r.name())) {
      throw new UserException(I18n.tr("servercreator.gibt_es_schon_beitreten_mc", "r", r.name(), "r2", r.name()));
    }
    if (mgr.proxy.getServer(r.name()).isPresent()) {
      throw new UserException(I18n.tr("servercreator.velocity_kennt_schon_einen_server", "r", r.name()));
    }
    if (!MinecraftVersions.atLeast(r.version(), r.type().minMajor, r.type().minMinor)) {
      throw new UserException(I18n.tr("servercreator.geht_hinter_velocity_erst_ab", "type", r.type().id(), "minMajor", r.type().minMajor, "minMinor", r.type().minMinor));
    }
    int ramMb = MinecraftVersions.parseRamMb(r.ram());
    String ramNode = r.options().get("node");
    NodeRegistry.Node rn = ramNode == null ? null : mgr.nodes.get(ramNode);
    // auf einem Homelab-Knoten gilt dessen Budget als Obergrenze, sonst maxram
    int ramLimit = rn != null && !rn.local() ? rn.maxRamMb : mgr.cfg.maxRamMb();
    if (ramMb < 512 || ramMb > ramLimit) {
      throw new UserException(I18n.tr("servercreator.ram_muss_zwischen_512m_und", "ramLimit", ramLimit, "value", (rn != null && !rn.local() ? I18n.tr("servercreator.budget_von", "name", rn.name) : ".")));
    }
    if (r.type() == ServerType.MODPACK) {
      ModpackInstaller.parse(r.options().get("pack"));
      ModpackInstaller.checkLoader(r.options().get("loader"));
      if ("LATEST".equals(r.version()) || MinecraftVersions.parse(r.version()) == null) {
        throw new UserException(I18n.tr("servercreator.fuer_modpacks_bitte_minecraft_version"));
      }
    } else if (r.options().containsKey("pack") || r.options().containsKey("loader")) {
      throw new UserException(I18n.tr("servercreator.pack_und_loader_gibt_es"));
    }
    if (r.type() == ServerType.NEOFORGE || r.type() == ServerType.FORGE) {
      if ("LATEST".equals(r.version()) || MinecraftVersions.parse(r.version()) == null) {
        throw new UserException(I18n.tr("servercreator.fuer_bitte_minecraft_version_angeben", "type", r.type().id()));
      }
    } else if (r.options().containsKey("loaderversion")) {
      throw new UserException(I18n.tr("servercreator.loaderversion_gibt_es_nur_bei"));
    }
    String channel = r.options().get("channel");
    if (channel != null) {
      if (r.type() != ServerType.PAPER) {
        throw new UserException(I18n.tr("servercreator.channel_gibt_es_nur_beim"));
      }
      if (!channel.equals("default") && !channel.equals("experimental")) {
        throw new UserException(I18n.tr("servercreator.channel_muss_default_oder_experimental"));
      }
    }
    if (r.type() == ServerType.CUSTOM) {
      String jar = r.options().get("jar");
      if (!"keep".equals(jar)) {
        JarInstaller.check(jar);
      }
      String kind = r.options().get("jarkind");
      if (kind != null && JarInstaller.Kind.of(kind) == null) {
        throw new UserException(I18n.tr("servercreator.jarkind_muss_paper_fabric_oder"));
      }
      if (r.options().containsKey("modrinth") && !"fabric".equals(kind)) {
        // Art steht erst nach dem Download fest – Modrinth geht nur bei Fabric zuverlässig
        throw new UserException(I18n.tr("servercreator.modrinth_geht_bei_eigenen_jars"));
      }
    } else if (r.options().containsKey("jar") || r.options().containsKey("jarkind")) {
      throw new UserException(I18n.tr("servercreator.jar_und_jarkind_gibt_es"));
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
        throw new UserException(I18n.tr("servercreator.pregen_ist_radius_in_bloecken"));
      }
      if (r.type() == ServerType.CUSTOM && "direct".equals(r.options().get("jarkind"))) {
        throw new UserException(I18n.tr("servercreator.vorgenerieren_geht_nicht_bei_direktverbindung"));
      }
    }
    String packsOpt = r.options().get("packs");
    if (packsOpt != null) {
      PluginPacks pk = mgr.packs;
      for (String id : packsOpt.split(",")) {
        if (pk == null || pk.get(id.strip()) == null) {
          throw new UserException(I18n.tr("servercreator.unbekanntes_paket_vorhanden_mc_packs", "strip", id.strip()));
        }
      }
    }
    String border = r.options().get("border");
    if (border != null) {
      if (!border.equals("true") && !border.equals("false")) {
        throw new UserException(I18n.tr("servercreator.border_muss_true_oder_false"));
      }
      if (pregen == null) {
        throw new UserException(I18n.tr("servercreator.border_gibt_es_nur_zusammen"));
      }
    }
    for (String k : ServerManager.INTERNAL_OPTIONS) {
      if (r.options().containsKey(k)) {
        throw new UserException(I18n.tr("servercreator.option_wird_automatisch_gesetzt", "k", k));
      }
    }
    for (Map.Entry<String, String> e : r.options().entrySet()) {
      if (!ServerManager.OPTION_ENV.containsKey(e.getKey()) && !ServerManager.SPECIAL_OPTIONS.contains(e.getKey())) {
        throw new UserException(I18n.tr("servercreator.unbekannte_option_moeglich_ram_java", "key", e.getKey(), "join", String.join(", ", ServerManager.OPTION_ENV.keySet())));
      }
      if (e.getKey().equals("pack") || e.getKey().equals("map") || e.getKey().equals("jar")
          || e.getKey().equals("packs")) {
        continue; // eigenes Format, eigene Prüfung
      }
      if (!ServerManager.OPTION_VALUE.matcher(e.getValue()).matches()) {
        throw new UserException(I18n.tr("servercreator.ungueltiger_wert_fuer", "key", e.getKey(), "value", e.getValue()));
      }
    }
    if (r.options().containsKey("map")) {
      MapInstaller.check(r.options().get("map"));
    }
    if (r.options().containsKey("template") && (mgr.templates == null
        || mgr.templates.get(r.options().get("template")) == null)) {
      throw new UserException(I18n.tr("servercreator.vorlage_gibt_es_nicht_mc", "options", r.options().get("template")));
    }
    String nodeName = r.options().get("node");
    if (nodeName != null && !nodeName.equals(NodeRegistry.LOCAL)) {
      NodeRegistry.Node n = mgr.nodes.get(nodeName);
      if (n == null) {
        throw new UserException(I18n.tr("servercreator.knoten_gibt_es_nicht_mc", "nodeName", nodeName));
      }
      if (!n.online && n.proxmox == null) {
        throw new UserException(I18n.tr("servercreator.knoten_ist_gerade_nicht_erreichbar", "nodeName", nodeName));
      }
    }
    String java = r.options().get("java");
    if (java != null && !java.matches("8|11|16|17|21|25")) {
      throw new UserException(I18n.tr("servercreator.java_muss_8_11_16"));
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
      progress.accept(I18n.tr("servercreator.vorhandener_ordner_fuer_gefunden_welt", "name", s.name));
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
        progress.accept(I18n.tr("servercreator.uebernehme_dateien_aus_vorlage", "tpl", tpl));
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
        progress.accept(I18n.tr("servercreator.lade_fuer", "slug", slug, "loader", s.loader, "version", s.version));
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
        progress.accept(I18n.tr("servercreator.uebertrage_dateien_zu_knoten", "name", node.name));
        fs.push(dir, s.name);
      }
      progress.accept(I18n.tr("servercreator.container_wird_angelegt", "image", image, "value", (node.local() ? "" : I18n.tr("servercreator.auf", "name", node.name))));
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
      progress.accept(I18n.tr("servercreator.nach_dem_start_wird_welt", "pregenOpt", pregenOpt, "value", ("true".equals(s.options.get("border")) ? I18n.tr("servercreator.mit_weltgrenze") : "")));
    }
    mgr.log.info(r.owner() + " hat " + s.name + " erstellt (" + s.type.id() + " " + s.version + ", "
        + s.ram + ", " + image + (s.remote() ? ", Knoten " + s.node : "") + ")");
    mgr.emit(I18n.shared(() -> I18n.tr("servercreator.wurde_von_erstellt", "name", s.name, "md", DiscordBot.md(r.owner()), "value", (s.pack != null ? I18n.tr("servercreator.modpack", "md", DiscordBot.md(s.pack)) : s.type.id() + " " + s.version), "value2", (s.remote() ? ", " + s.node : ""))), null);
    if (s.direct()) {
      progress.accept(I18n.tr("servercreator.hinweis_kann_nicht_ueber_netzwerk", "orDefault", s.options.getOrDefault("jarsoftware", "Diese Jar"), "connectAddress", mgr.routing.connectAddress(s), "publicPort", s.publicPort()));
    }
    progress.accept(s.type.isModded()
        ? I18n.tr("servercreator.mod_server_wird_installiert_beim")
        : I18n.tr("servercreator.server_software_wird_geladen_und"));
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
    throw new UserException(I18n.tr("servercreator.keine_freien_ports_mehr_auf", "name", node.name, "portFrom", node.portFrom, "portTo", node.portTo));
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
    throw new UserException(I18n.tr("servercreator.keine_freien_ports_fuer_direktverbindungen", "value", r[0], "value2", r[1]));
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
        throw new UserException(I18n.tr("servercreator.auf_ist_nicht_genug_ram", "name", node.name, "exclude", exclude, "gb", HostStats.gb(need), "gb2", HostStats.gb(used), "gb3", HostStats.gb(node.maxRamMb), "value", (there.isEmpty() ? "." : I18n.tr("servercreator.stoppe_dort_einen_server_oder", "join", String.join(", ", there.stream().map(x -> x.name).sorted().toList())))));
      }
      return;
    }
    HostStats.Mem mem = HostStats.memory();
    if (mem != null) {
      int reserve = mgr.cfg.ramReserveMb();
      if (mem.availableMb() - need < reserve) {
        List<String> running = mgr.servers.values().stream().filter(x -> x.running && !x.remote())
            .map(x -> x.name).sorted().toList();
        throw new UserException(I18n.tr("servercreator.zu_wenig_freier_ram_braucht", "exclude", exclude, "gb", HostStats.gb(need), "gb2", HostStats.gb(mem.availableMb()), "gb3", HostStats.gb(reserve), "value", (running.isEmpty()
                ? I18n.tr("servercreator.laeuft_noch_etwas_ausserhalb_von")
                : I18n.tr("servercreator.stoppe_einen_server_oder_nimm", "join", String.join(", ", running)))));
      }
    }
    List<String> others = mgr.servers.values().stream()
        .filter(x -> x.running && !x.remote() && !x.name.equals(exclude))
        .map(x -> x.name).sorted().toList();
    if (others.size() >= mgr.cfg.maxRunning()) {
      throw new UserException(I18n.tr("servercreator.es_laufen_schon_von_max", "size", others.size(), "maxRunning", mgr.cfg.maxRunning(), "join", String.join(", ", others)));
    }
  }
}
