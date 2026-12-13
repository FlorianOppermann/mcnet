package de.oppermann.mcnet.server;

import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.node.NodeRegistry;
import java.util.LinkedHashMap;
import java.util.Map;

/** Ein dynamischer Server. Docker-Labels sind die einzige "Datenbank". */
public final class ManagedServer {

  static final String LABEL_MANAGED = "mcnet.managed";
  static final String CONTAINER_PREFIX = "mcnet-";

  public final String name;
  public final ServerType type;
  public volatile String version;
  public final String ram;
  public final String owner;
  public final long createdAt;

  /** Optionen beim Erstellen (mode, seed, map, …) – für Klonen, Zurücksetzen und Vorlagen. */
  public volatile Map<String, String> options = new LinkedHashMap<>();
  /** Nur bei Modpacks: Quelle (pack=…) und Loader. */
  public volatile String pack;
  public volatile String loader;
  /** RCON-Passwort (für automatisches OP); null bei Servern aus älteren Versionen. */
  public volatile String rconPassword;
  public volatile boolean running;
  /** Knoten ("local" oder z. B. "homelab") und – bei entfernten Knoten – veröffentlichte Ports. */
  public volatile String node = NodeRegistry.LOCAL;
  /** Zuletzt gemessene TPS (nur Paper/Purpur/(Neo)Forge) oder null. */
  public volatile Double tps;
  public volatile int port;
  public volatile int rconPort;
  /** Zuletzt gemessene Auslastung (nur wenn running). */
  public volatile DockerClient.Usage usage;
  public volatile RegisteredServer registered;
  /** Tatsächliche Minecraft-Version laut Server-List-Ping (wichtig bei "LATEST"), sonst null. */
  public volatile String mcVersion;

  /** Bei eigenen Jars: wie der Server eingebunden ist (paper, fabric, direct), sonst null. */
  public JarInstaller.Kind jarKind() {
    return type == ServerType.CUSTOM ? JarInstaller.Kind.of(options.getOrDefault("jarkind", "direct")) : null;
  }

  /** Paper oder Paper-basierte eigene Jar (Befehle wie /tps, paper-global.yml). */
  public boolean paperLike() {
    return type.isPaperLike() || jarKind() == JarInstaller.Kind.PAPER;
  }

  /** Eigene Jar ohne Proxy-Unterstützung: eigener öffentlicher Port, Spieler verbinden sich direkt. */
  public boolean direct() {
    return jarKind() == JarInstaller.Kind.DIRECT;
  }

  /** Öffentlicher Port eines Direkt-Servers (0 = keiner). */
  public int publicPort() {
    try {
      return Integer.parseInt(options.getOrDefault("publicport", "0"));
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /** Protokollnummer aus dem letzten Ping (0 = unbekannt). */
  public volatile int protocol;

  /** Spieler auf einem Direkt-Server (zählt Velocity nicht mit) – von der Leistungsmessung per RCON. */
  public volatile int directPlayers;

  /** Version zum Anzeigen: "1.21.4", bei LATEST "latest (1.21.4)" sobald bekannt. */
  public String versionLabel() {
    String v = version == null ? "" : version.trim();
    String mc = mcVersion;
    String lower = v.toLowerCase(java.util.Locale.ROOT);
    if (v.isEmpty() || lower.equals("latest") || lower.equals("snapshot")) {
      String base = v.isEmpty() ? "latest" : lower;
      return mc == null ? base : base + " (" + mc + ")";
    }
    return v;
  }

  public ManagedServer(String name, ServerType type, String version, String ram, String owner,
      long createdAt) {
    this.name = name;
    this.type = type;
    this.version = version;
    this.ram = ram;
    this.owner = owner;
    this.createdAt = createdAt;
  }

  public boolean remote() {
    return !NodeRegistry.LOCAL.equals(node);
  }

  String container() {
    return CONTAINER_PREFIX + name;
  }

  public Map<String, Object> labels() {
    Map<String, Object> l = new LinkedHashMap<>();
    l.put(LABEL_MANAGED, "true");
    l.put("mcnet.name", name);
    l.put("mcnet.type", type.id());
    l.put("mcnet.version", version);
    l.put("mcnet.ram", ram);
    l.put("mcnet.owner", owner);
    l.put("mcnet.created", Long.toString(createdAt));
    if (rconPassword != null) {
      l.put("mcnet.rcon", rconPassword);
    }
    if (pack != null) {
      l.put("mcnet.pack", pack);
    }
    if (loader != null) {
      l.put("mcnet.loader", loader);
    }
    if (!options.isEmpty()) {
      l.put("mcnet.options", Json.write(options));
    }
    if (!NodeRegistry.LOCAL.equals(node)) {
      l.put("mcnet.node", node);
      l.put("mcnet.port", Integer.toString(port));
      l.put("mcnet.rconport", Integer.toString(rconPort));
    }
    return l;
  }

  /** Aus einem Eintrag von GET /containers/json; null bei kaputten Labels. */
  public static ManagedServer fromContainer(Map<String, Object> c) {
    Map<String, Object> l = Json.obj(c.get("Labels"));
    String name = Json.str(l, "mcnet.name");
    String type = Json.str(l, "mcnet.type");
    if (name == null || type == null) {
      return null;
    }
    long created;
    try {
      created = Long.parseLong(String.valueOf(l.getOrDefault("mcnet.created", "0")));
    } catch (NumberFormatException e) {
      created = 0;
    }
    ManagedServer s = new ManagedServer(name, ServerType.parse(type),
        String.valueOf(l.getOrDefault("mcnet.version", "LATEST")),
        String.valueOf(l.getOrDefault("mcnet.ram", "2G")),
        String.valueOf(l.getOrDefault("mcnet.owner", "?")),
        created);
    s.rconPassword = Json.str(l, "mcnet.rcon");
    s.pack = Json.str(l, "mcnet.pack");
    s.loader = Json.str(l, "mcnet.loader");
    String opts = Json.str(l, "mcnet.options");
    if (opts != null) {
      try {
        for (Map.Entry<String, Object> e : Json.obj(Json.parse(opts)).entrySet()) {
          s.options.put(e.getKey(), String.valueOf(e.getValue()));
        }
      } catch (RuntimeException ignored) {
        // kaputtes Label → ohne Optionen
      }
    }
    s.running = "running".equals(Json.str(c, "State"));
    String node = Json.str(l, "mcnet.node");
    if (node != null) {
      s.node = node;
      try {
        s.port = Integer.parseInt(String.valueOf(l.get("mcnet.port")));
        s.rconPort = Integer.parseInt(String.valueOf(l.get("mcnet.rconport")));
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return s;
  }
}
