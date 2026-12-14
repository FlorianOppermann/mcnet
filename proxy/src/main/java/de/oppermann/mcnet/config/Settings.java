package de.oppermann.mcnet.config;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.server.MinecraftVersions;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Konfiguration – kommt komplett aus Umgebungsvariablen (siehe .env / docker-compose.yml). */
public record Settings(
    String dockerUrl,
    String network,
    Path serversDir,
    String hostServersDir,
    String secret,
    Set<String> admins,
    boolean everyoneIsAdmin,
    int maxRunning,
    String defaultRam,
    int maxRamMb,
    int idleMinutes,
    int startTimeoutSeconds,
    boolean stopOnShutdown,
    String image,
    String lobbyServer,
    String timezone,
    int connectDelaySeconds,
    boolean autoOp,
    int ramReserveMb,
    String directPorts,
    boolean dynamicHeap
) {

  public static Settings fromEnv() {
    return fromMap(System.getenv());
  }

  public static Settings fromMap(Map<String, String> env) {
    String secret = get(env, "VELOCITY_FORWARDING_SECRET", "");
    if (secret.isBlank()) {
      throw new IllegalStateException(I18n.tr("settings.velocity_forwarding_secret_ist_nicht"));
    }
    String hostDir = get(env, "MCNET_HOST_SERVERS_DIR", "");
    if (hostDir.isBlank() || !hostDir.startsWith("/")) {
      throw new IllegalStateException(
          I18n.tr("settings.mcnet_host_servers_dir_muss", "hostDir", hostDir));
    }
    String adminsRaw = get(env, "MCNET_ADMINS", "");
    Set<String> admins = Arrays.stream(adminsRaw.split(","))
        .map(String::trim)
        .filter(s -> !s.isEmpty())
        .map(s -> s.toLowerCase(Locale.ROOT))
        .collect(Collectors.toUnmodifiableSet());
    String defaultRam = get(env, "MCNET_DEFAULT_RAM", "2G");
    int maxRam = MinecraftVersions.parseRamMb(get(env, "MCNET_MAX_RAM", "4G"));
    if (MinecraftVersions.parseRamMb(defaultRam) > maxRam) {
      throw new IllegalStateException(I18n.tr("settings.mcnet_default_ram_ist_groesser"));
    }
    return new Settings(
        get(env, "MCNET_DOCKER_URL", "http://docker-proxy:2375"),
        get(env, "MCNET_NETWORK", "mcnet"),
        Path.of(get(env, "MCNET_SERVERS_DIR", "/servers")),
        stripSlash(hostDir),
        secret,
        admins,
        admins.contains("*"),
        Integer.parseInt(get(env, "MCNET_MAX_RUNNING", "2")),
        defaultRam,
        maxRam,
        Integer.parseInt(get(env, "MCNET_IDLE_MINUTES", "10")),
        Integer.parseInt(get(env, "MCNET_START_TIMEOUT", "600")),
        Boolean.parseBoolean(get(env, "MCNET_STOP_ON_SHUTDOWN", "true")),
        get(env, "MCNET_IMAGE", "itzg/minecraft-server"),
        get(env, "MCNET_LOBBY", "lobby"),
        get(env, "TZ", "Europe/Berlin"),
        Integer.parseInt(get(env, "MCNET_CONNECT_DELAY", "5")),
        Boolean.parseBoolean(get(env, "MCNET_AUTO_OP", "true")),
        MinecraftVersions.parseRamMb(get(env, "MCNET_RAM_RESERVE", "512M")),
        get(env, "MCNET_DIRECT_PORTS", "25600-25619"),
        // Heap wächst nach Bedarf und gibt freien Speicher zurück; RAM-Budget nach echtem Verbrauch
        Boolean.parseBoolean(get(env, "MCNET_DYNAMIC_HEAP", "true")));
  }

  /** Port-Bereich für Server mit Direktverbindung (eigene Jars ohne Proxy-Unterstützung) – {von, bis}. */
  public int[] directPortRange() {
    String[] p = directPorts.split("-");
    try {
      int a = Integer.parseInt(p[0].trim());
      int b = p.length > 1 ? Integer.parseInt(p[1].trim()) : a;
      return new int[] {Math.min(a, b), Math.max(a, b)};
    } catch (NumberFormatException e) {
      return new int[] {25600, 25619};
    }
  }

  /** Kopie mit den im Spiel geänderten Werten (null = Wert aus .env behalten). */
  public Settings withRuntime(Integer maxRunning, String defaultRam, Integer maxRamMb, Integer idleMinutes,
      Integer ramReserveMb) {
    return new Settings(dockerUrl, network, serversDir, hostServersDir, secret, admins,
        everyoneIsAdmin,
        maxRunning != null ? maxRunning : this.maxRunning,
        defaultRam != null ? defaultRam : this.defaultRam,
        maxRamMb != null ? maxRamMb : this.maxRamMb,
        idleMinutes != null ? idleMinutes : this.idleMinutes,
        startTimeoutSeconds, stopOnShutdown, image, lobbyServer, timezone, connectDelaySeconds,
        autoOp, ramReserveMb != null ? ramReserveMb : this.ramReserveMb, directPorts, dynamicHeap);
  }

  public static String formatRam(int mb) {
    return mb % 1024 == 0 ? (mb / 1024) + "G" : mb + "M";
  }

  private static String get(Map<String, String> env, String key, String def) {
    String v = env.get(key);
    return v == null || v.isBlank() ? def : v.trim();
  }

  private static String stripSlash(String p) {
    return p.length() > 1 && p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
  }
}
