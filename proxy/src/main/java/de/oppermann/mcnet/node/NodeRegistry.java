package de.oppermann.mcnet.node;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.server.MinecraftVersions;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Knoten = Docker-Hosts, auf denen Server laufen. "local" ist der Hetzner-Server selbst,
 * weitere (z. B. "homelab") werden über Tailscale angesprochen und stehen in nodes.properties.
 */
public final class NodeRegistry {

  public static final String LOCAL = "local";
  static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,15}");
  static final Pattern IP = Pattern.compile("[0-9a-fA-F.:]{3,45}");

  public static final class Node {
    public final String name;
    public final DockerClient docker;
    public final ServerFiles files;
    /** Adresse, unter der Velocity die Server des Knotens erreicht (Tailscale-IP); null = lokal. */
    public final String address;
    /** Host-Pfad des Server-Ordners auf dem Knoten. */
    public final String hostDir;
    public final int maxRamMb;
    public final int portFrom;
    public final int portTo;
    public volatile boolean online = true;
    public volatile String lastError;
    /** Optional: Proxmox-Steuerung (Container bei Bedarf starten/stoppen). */
    public volatile ProxmoxClient proxmox;
    public volatile int powerIdleMinutes = 15;
    /** Von mcnet heruntergefahren – dann ist "offline" gewollt, keine Warnung. */
    public volatile boolean poweredOff;
    public volatile long idleSince;
    /** Plattenbelegung (0–100) oder -1. */
    public volatile int diskPercent = -1;

    public Node(String name, DockerClient docker, ServerFiles files, String address, String hostDir,
        int maxRamMb, int portFrom, int portTo) {
      this.name = name;
      this.docker = docker;
      this.files = files;
      this.address = address;
      this.hostDir = hostDir;
      this.maxRamMb = maxRamMb;
      this.portFrom = portFrom;
      this.portTo = portTo;
    }

    public boolean local() {
      return address == null;
    }
  }

  private volatile Map<String, Node> nodes;
  private final Path file;

  public NodeRegistry(Node local, Path file) {
    this.file = file;
    this.nodes = Map.of(LOCAL, local);
  }

  public Node get(String name) {
    return nodes.get(name == null ? LOCAL : name.toLowerCase(Locale.ROOT));
  }

  public Node local() {
    return nodes.get(LOCAL);
  }

  public Collection<Node> all() {
    return List.copyOf(nodes.values());
  }

  public List<Node> remote() {
    return nodes.values().stream().filter(n -> !n.local()).toList();
  }

  /** Liest nodes.properties neu; liefert eine Zusammenfassung. */
  public synchronized String reload() {
    Properties p = new Properties();
    try {
      if (!Files.exists(file)) {
        Files.createDirectories(file.getParent());
        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
          w.write("""
              # Weitere Knoten (z. B. dein Homelab über Tailscale). Änderungen werden automatisch übernommen.
              # Am einfachsten: auf dem Knoten den Installer ausführen, dann hier "sudo mcnet node add <code>".
              # Beispiel:
              # homelab.docker=http://100.101.102.103:2375
              # homelab.address=100.101.102.103
              # homelab.dir=/opt/mcnet-node/servers
              # homelab.maxram=8G
              # homelab.ports=25600-25699
              # Optional: Container bei Bedarf über Proxmox starten/stoppen (README → Proxmox-Steuerung)
              # homelab.proxmox=https://192.168.1.10:8006
              # homelab.proxmox.token=root@pam!mcnet=00000000-0000-0000-0000-000000000000
              # homelab.proxmox.node=pve
              # homelab.proxmox.vmid=113
              # homelab.proxmox.fingerprint=AB:CD:…
              # homelab.proxmox.idle=15
              """);
        }
      }
      try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
        p.load(r);
      }
    } catch (IOException e) {
      return I18n.tr("noderegistry.nodes_properties_nicht_lesbar", "message", e.getMessage());
    }
    Map<String, Node> fresh = new LinkedHashMap<>();
    List<String> errors = new ArrayList<>();
    for (String key : p.stringPropertyNames()) {
      if (!key.endsWith(".docker")) {
        continue;
      }
      String name = key.substring(0, key.length() - ".docker".length()).toLowerCase(Locale.ROOT);
      try {
        fresh.put(name, parse(name, p));
      } catch (UserException e) {
        errors.add(name + ": " + e.getMessage());
      }
    }
    Map<String, Node> next = new LinkedHashMap<>();
    next.put(LOCAL, nodes.get(LOCAL));
    next.putAll(fresh);
    nodes = java.util.Collections.unmodifiableMap(next);
    return I18n.tr("noderegistry.zusaetzliche_r_knoten", "size", fresh.size(), "value", (fresh.isEmpty() ? "" : ": " + String.join(", ", fresh.keySet())), "value2", (errors.isEmpty() ? "" : I18n.tr("noderegistry.fehler", "join", String.join("; ", errors))));
  }

  public static Node parse(String name, Properties p) {
    if (!NAME.matcher(name).matches() || name.equals(LOCAL)) {
      throw new UserException(I18n.tr("noderegistry.knotenname_ungueltig_a_z_0"));
    }
    String docker = p.getProperty(name + ".docker", "").trim();
    if (!docker.matches("http://[A-Za-z0-9.:\\-\\[\\]]+(:[0-9]{1,5})?/?")) {
      throw new UserException(I18n.tr("noderegistry.docker_muss_http_2375_sein"));
    }
    String address = p.getProperty(name + ".address", "").trim();
    if (!IP.matcher(address).matches()) {
      throw new UserException(I18n.tr("noderegistry.address_fehlt_tailscale_ip_des"));
    }
    String dir = p.getProperty(name + ".dir", "/opt/mcnet-node/servers").trim();
    if (!dir.matches("/[A-Za-z0-9_./\\-]+")) {
      throw new UserException(I18n.tr("noderegistry.dir_muss_absoluter_pfad_sein"));
    }
    int maxRam;
    try {
      maxRam = MinecraftVersions.parseRamMb(p.getProperty(name + ".maxram", "4G").trim());
    } catch (RuntimeException e) {
      throw new UserException(I18n.tr("noderegistry.maxram_ungueltig_z_b_8g"));
    }
    int from = 25600;
    int to = 25699;
    String ports = p.getProperty(name + ".ports", "").trim();
    if (!ports.isEmpty()) {
      String[] pp = ports.split("-");
      try {
        from = Integer.parseInt(pp[0].trim());
        to = Integer.parseInt(pp[1].trim());
      } catch (RuntimeException e) {
        throw new UserException(I18n.tr("noderegistry.ports_muss_z_b_25600"));
      }
      if (from < 1024 || to > 65000 || to - from < 3) {
        throw new UserException(I18n.tr("noderegistry.ports_ausserhalb_102465000_oder_zu"));
      }
    }
    DockerClient dc = new DockerClient(docker);
    Node n = new Node(name, dc, new ServerFiles.Remote(dc, dir), address, dir, maxRam, from, to);
    String pve = p.getProperty(name + ".proxmox", "").trim();
    if (!pve.isEmpty()) {
      if (!pve.matches("https://[A-Za-z0-9.:\\-\\[\\]]+(:[0-9]{1,5})?/?")) {
        throw new UserException(I18n.tr("noderegistry.proxmox_muss_https_8006_sein"));
      }
      String token = p.getProperty(name + ".proxmox.token", "").trim();
      if (!token.matches("[A-Za-z0-9._@\\-]+![A-Za-z0-9._\\-]+=[0-9a-fA-F\\-]{36}")) {
        throw new UserException(I18n.tr("noderegistry.proxmox_token_muss_user_pam"));
      }
      String pveNode = p.getProperty(name + ".proxmox.node", "pve").trim();
      if (!pveNode.matches("[A-Za-z0-9.\\-]{1,63}")) {
        throw new UserException(I18n.tr("noderegistry.proxmox_node_ungueltig"));
      }
      int vmid;
      try {
        vmid = Integer.parseInt(p.getProperty(name + ".proxmox.vmid", "").trim());
      } catch (NumberFormatException e) {
        throw new UserException(I18n.tr("noderegistry.proxmox_vmid_fehlt_z_b"));
      }
      String type = p.getProperty(name + ".proxmox.type", "lxc").trim();
      if (!type.equals("lxc") && !type.equals("qemu")) {
        throw new UserException(I18n.tr("noderegistry.proxmox_type_muss_lxc_oder"));
      }
      n.proxmox = new ProxmoxClient(pve, token, pveNode, vmid, type,
          p.getProperty(name + ".proxmox.fingerprint", "").trim());
      try {
        n.powerIdleMinutes = Integer.parseInt(p.getProperty(name + ".proxmox.idle", "15").trim());
      } catch (NumberFormatException e) {
        throw new UserException(I18n.tr("noderegistry.proxmox_idle_muss_zahl_minuten"));
      }
    }
    return n;
  }
}
