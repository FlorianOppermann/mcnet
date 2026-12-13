package de.oppermann.mcnet.node;

import static org.junit.jupiter.api.Assertions.assertTrue;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.docker.DockerClient;
import de.oppermann.mcnet.server.HealthWatch;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class HostStatsTest {
  static String err(Runnable r) { try { r.run(); return null; } catch (UserException e) { return e.getMessage(); } }
  @Test
  void readsMemoryAndContainerStats() throws Exception {
    Path mi = Files.createTempFile("meminfo", "");
    Files.writeString(mi, "MemTotal:        7987200 kB\nMemFree:          100000 kB\nMemAvailable:    5242880 kB\n");
    HostStats.meminfo = mi;
    HostStats.Mem m = HostStats.memory();
    assertTrue(m.totalMb() == 7800 && m.availableMb() == 5120, "meminfo " + m);
    Map<String,Object> s = Json.obj(Json.parse("{\"memory_stats\":{\"usage\":3221225472,\"limit\":5368709120,\"stats\":{\"inactive_file\":1073741824}},"
      + "\"cpu_stats\":{\"cpu_usage\":{\"total_usage\":2000000000},\"system_cpu_usage\":20000000000,\"online_cpus\":4},"
      + "\"precpu_stats\":{\"cpu_usage\":{\"total_usage\":1000000000},\"system_cpu_usage\":16000000000}}"));
    DockerClient.Usage u = DockerClient.parseStats(s);
    assertTrue(u.memMb() == 2048 && u.limitMb() == 5120 && Math.round(u.cpuPercent()) == 100, "stats " + u);
    ManagedServer ms = new ManagedServer("x", ServerType.PAPER, "1.21.4", "2G", "o", 1); ms.running = true; ms.usage = u;
    assertTrue(HealthWatch.usageText(ms).equals("RAM 2,0/5,0 GB · CPU 100 %"), "usage text " + HealthWatch.usageText(ms));

    com.velocitypowered.api.proxy.ProxyServer px = (com.velocitypowered.api.proxy.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
        HostStatsTest.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ProxyServer.class},
        (pr, mm, args) -> mm.getName().equals("getServer") ? Optional.empty() : null);
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET","x","MCNET_HOST_SERVERS_DIR","/opt/x","MCNET_MAX_RAM","8G"));
    assertTrue(cfg.ramReserveMb() == 512, "reserve default");
    ServerManager mgr = new ServerManager(px, null, TestSupport.LOG, cfg);
    assertTrue(err(() -> mgr.creator().validate(new ServerManager.CreateRequest("cr", ServerType.NEOFORGE, "LATEST", "4G", "o", Map.of()))).contains("Minecraft-Version"), "neoforge needs version");
    assertTrue(err(() -> mgr.creator().validate(new ServerManager.CreateRequest("cr", ServerType.NEOFORGE, "1.21.1", "4G", "o", Map.of("loaderversion","21.1.249")))) == null, "neoforge valid");
    assertTrue(err(() -> mgr.creator().validate(new ServerManager.CreateRequest("cr", ServerType.PAPER, "1.21.1", "2G", "o", Map.of("loaderversion","1")))) != null, "loaderversion only modded");
    ManagedServer cr = new ManagedServer("cr", ServerType.NEOFORGE, "1.21.1", "4G", "o", 1); cr.loader = "neoforge";
    String js = Json.write(mgr.containers().buildSpec(cr, "img", Map.of("loaderversion","21.1.249")));
    assertTrue(js.contains("TYPE=NEOFORGE") && js.contains("NEOFORGE_VERSION=21.1.249") && js.contains("ALLOW_FLIGHT=TRUE") && js.contains("\"mcnet.loader\":\"neoforge\""), "neoforge spec");
    assertTrue(ModpackInstaller.javaTag("neoforge", "1.21.1").equals("java21"), "java21");
  }
}
