package de.oppermann.mcnet;

import de.oppermann.mcnet.command.CreateWizard;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ModpackInstaller;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.*;
import java.util.*;

public class SelfTest4 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static String err(Runnable r) { try { r.run(); return null; } catch (UserException e) { return e.getMessage(); } }

  public static void main(String[] a) throws Exception {
    check(ModpackInstaller.parse("curseforge:craftoria").env().equals(List.of("TYPE=AUTO_CURSEFORGE", "CF_SLUG=craftoria")), "cf slug");
    check(ModpackInstaller.parse("https://www.curseforge.com/minecraft/modpacks/craftoria").env().get(1).startsWith("CF_PAGE_URL=https://"), "cf url");
    check(ModpackInstaller.parse("mr:cobblemon-fabric").env().equals(List.of("TYPE=MODRINTH", "MODRINTH_MODPACK=cobblemon-fabric")), "modrinth slug");
    check(ModpackInstaller.parse("https://modrinth.com/modpack/cobblemon-fabric/version/1.6").env().get(1).contains("/version/1.6"), "modrinth url");
    check(err(() -> ModpackInstaller.parse("craftoria")) != null, "bare slug rejected");
    check(err(() -> ModpackInstaller.parse("curseforge:bad slug")) != null, "bad slug rejected");
    check(ModpackInstaller.javaTag("forge", "1.16.5").equals("java8") && ModpackInstaller.javaTag("neoforge", "1.21.1").equals("java21") && ModpackInstaller.javaTag("forge", "1.20.1").equals("java17"), "java tags");

    Path tmp = Files.createTempDirectory("mp");
    Settings cfg = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET","s3c\"r","MCNET_HOST_SERVERS_DIR","/opt/x","MCNET_SERVERS_DIR",tmp.toString(),"MCNET_MAX_RAM","8G"));
    com.velocitypowered.api.proxy.ProxyServer px = (com.velocitypowered.api.proxy.ProxyServer) java.lang.reflect.Proxy.newProxyInstance(
        SelfTest4.class.getClassLoader(), new Class<?>[]{com.velocitypowered.api.proxy.ProxyServer.class},
        (pr, meth, args) -> meth.getName().equals("getServer") ? Optional.empty() : null);
    ServerManager m = new ServerManager(px, null, null, cfg);
    Map<String,String> o = new LinkedHashMap<>(Map.of("pack","curseforge:craftoria","loader","NeoForge"));
    check(err(() -> m.validate(new ServerManager.CreateRequest("cr", ServerType.MODPACK, "LATEST", "6G", "x", o))).contains("Minecraft-Version"), "modpack needs version");
    check(err(() -> m.validate(new ServerManager.CreateRequest("cr", ServerType.MODPACK, "1.21.1", "6G", "x", o))) == null, "modpack valid");
    check(err(() -> m.validate(new ServerManager.CreateRequest("cr", ServerType.PAPER, "1.21.1", "2G", "x", Map.of("pack","cf:x")))) != null, "pack only for modpack");
    check(err(() -> m.validate(new ServerManager.CreateRequest("cr", ServerType.MODPACK, "1.21.1", "6G", "x", Map.of("pack","cf:x","loader","quilt")))) != null, "bad loader");
    ManagedServer s = new ManagedServer("cr", ServerType.MODPACK, "1.21.1", "6G", "x", 1);
    s.pack = "curseforge:craftoria"; s.loader = "neoforge";
    String js = Json.write(m.containers().buildSpec(s, "itzg/minecraft-server:java21", Map.of()));
    check(js.contains("TYPE=AUTO_CURSEFORGE") && js.contains("CF_SLUG=craftoria") && js.contains("VERSION=1.21.1") && !js.contains("TYPE=\"") && js.contains("ALLOW_FLIGHT=TRUE") && js.contains("\"mcnet.pack\":\"curseforge:craftoria\""), "modpack spec");
    m.containers().writeProxyConfig(s, tmp.resolve("cr"));
    String pcf = Files.readString(tmp.resolve("cr/config/proxy-compatible-forge.toml"));
    check(pcf.contains("[forwarding]") && pcf.contains("secret = \"s3c\\\"r\""), "pcf config " + pcf);
    Map<String,Object> c = new LinkedHashMap<>(); c.put("State","exited"); c.put("Labels", s.labels());
    ManagedServer back = ManagedServer.fromContainer(c);
    check(back.type == ServerType.MODPACK && "neoforge".equals(back.loader) && "curseforge:craftoria".equals(back.pack), "labels roundtrip");

    CreateWizard.Draft d = new CreateWizard.Draft("2G");
    d.set("name", "cr"); d.set("type", "modpack"); d.set("pack", "curseforge:craftoria");
    check(String.join(" ", d.toCreateArgs()).equals("create cr modpack 1.21.1 ram=2G mode=survival difficulty=normal level=normal pack=curseforge:craftoria loader=neoforge"), "wizard modpack " + String.join(" ", d.toCreateArgs()));
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }
}
