package de.oppermann.mcnet.server;

import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.NodeRegistry;
import de.oppermann.mcnet.node.ServerFiles;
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

/** Docker-Container eines Servers: Image, Umgebungsvariablen, Ports und die Proxy-Konfiguration (Modern Forwarding) für die Server-Software. */
public final class ContainerSpecs {

  private final ServerManager mgr;

  ContainerSpecs(ServerManager mgr) {
    this.mgr = mgr;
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
    if (mgr.cfg.dynamicHeap()) {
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
    env.add("TZ=" + mgr.cfg.timezone());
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
      String envName = ServerManager.OPTION_ENV.get(e.getKey());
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
    NodeRegistry.Node node = mgr.nodeOf(s);
    host.put("Binds", List.of(node.hostDir + "/" + s.name + ":/data"));
    host.put("Memory", MinecraftVersions.containerLimitBytes(MinecraftVersions.parseRamMb(s.ram)));
    if (node.local()) {
      host.put("NetworkMode", mgr.cfg.network());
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
      ModpackInstaller.writeProxyConfig(dir, s.loader, mgr.cfg.secret());
      return;
    }
    if (s.direct()) {
      return; // läuft ohne Velocity
    }
    String secret = mgr.cfg.secret().replace("'", "''");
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
          """.formatted(mgr.cfg.secret().replace("\\", "\\\\").replace("\"", "\\\"")));
    }
  }

  private static void writeIfAbsent(Path file, String content) throws IOException {
    if (!Files.exists(file)) {
      Files.createDirectories(file.getParent());
      Files.writeString(file, content, StandardCharsets.UTF_8);
    }
  }

  /** Passt das Speichermodell des Containers (MEMORY= vs. INIT/MAX_MEMORY) nicht mehr zur Einstellung? */
  public boolean memoryModeOutdated(Map<String, Object> info) {
    Object env = info == null ? null : Json.obj(info.get("Config")).get("Env");
    if (!(env instanceof List<?> l) || l.isEmpty()) {
      return false; // unbekannt – nichts anfassen
    }
    boolean fixed = l.stream().anyMatch(e -> String.valueOf(e).startsWith("MEMORY="));
    boolean dynamic = l.stream().anyMatch(e -> String.valueOf(e).startsWith("MAX_MEMORY="));
    return mgr.cfg.dynamicHeap() ? fixed && !dynamic : dynamic && !fixed;
  }

  /** Passendes Image für den aktuellen Stand des Servers (Java-Version). */
  String imageFor(ManagedServer s) {
    String java = s.options.get("java");
    return mgr.cfg.image() + ":" + (java != null ? "java" + java
        : s.type.isModded() ? ModpackInstaller.javaTag(s.loader, s.version) : MinecraftVersions.javaTag(s.version));
  }

  static boolean hasProxyMod(ServerFiles fs, String name) {
    try {
      return fs.list(name + "/mods").stream().anyMatch(f -> isProxyMod(f.name()));
    } catch (IOException | RuntimeException e) {
      return false;
    }
  }

  static boolean isProxyMod(String fileName) {
    String n = fileName.toLowerCase(Locale.ROOT);
    return n.contains("proxy-compatible-forge") || n.contains("proxycompatibleforge")
        || n.startsWith("pcf") || n.contains("fabricproxy-lite");
  }

  static boolean hasProxyMod(Path dir) {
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
}
