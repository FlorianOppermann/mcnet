package de.oppermann.mcnet;

import de.oppermann.mcnet.content.PluginBrowser;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.MapInstaller;
import de.oppermann.mcnet.server.ServerType;
import de.oppermann.mcnet.server.Templates;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class SelfTest8 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static String err(Runnable r) { try { r.run(); return null; } catch (UserException e) { return e.getMessage(); } }
  static void zip(Path z, Map<String,String> entries) throws Exception {
    try (ZipOutputStream zo = new ZipOutputStream(Files.newOutputStream(z))) {
      for (var e : entries.entrySet()) { zo.putNextEntry(new ZipEntry(e.getKey())); zo.write(e.getValue().getBytes()); zo.closeEntry(); }
    }
  }
  public static void main(String[] a) throws Exception {
    // --- Vorlagen
    Path data = Files.createTempDirectory("mcnet-data");
    Templates tp = new Templates(data);
    tp.save(new Templates.Template("survival", "paper", "1.21.4", "3G", Map.of("difficulty","hard"), false, false, "s1", 1L));
    Templates.Template t = tp.get("survival");
    check(t != null && t.ram().equals("3G") && t.options().get("difficulty").equals("hard"), "template roundtrip");
    check(tp.list().size() == 1, "template list");
    check(err(() -> Templates.checkName("../x")) != null, "template name guard");
    Path sroot = Files.createTempDirectory("sroot");
    Path srv = Files.createDirectories(sroot.resolve("p"));
    ServerFiles.Local lf = new ServerFiles.Local(sroot);
    Files.createDirectories(srv.resolve("plugins")); Files.writeString(srv.resolve("plugins/a.jar"), "x");
    Files.createDirectories(srv.resolve("world")); Files.writeString(srv.resolve("world/level.dat"), "w");
    Files.createDirectories(srv.resolve("logs")); Files.writeString(srv.resolve("logs/latest.log"), "l");
    Files.writeString(srv.resolve("paper.jar"), "j"); Files.writeString(srv.resolve("server.properties"), "p");
    tp.snapshot(lf, "p", "survival", false);
    Path f = tp.filesDir("survival");
    check(Files.exists(f.resolve("plugins/a.jar")) && Files.exists(f.resolve("server.properties")), "snapshot copies plugins/config");
    check(!Files.exists(f.resolve("world")) && !Files.exists(f.resolve("logs")) && !Files.exists(f.resolve("paper.jar")), "snapshot skips world/logs/jar");
    tp.snapshot(lf, "p", "survival", true);
    check(Files.exists(f.resolve("world/level.dat")), "snapshot with world");
    Path neu = Files.createTempDirectory("neu");
    tp.applyFiles("survival", neu);
    check(Files.exists(neu.resolve("plugins/a.jar")) && Files.exists(neu.resolve("world/level.dat")), "apply template files");
    tp.delete("survival");
    check(tp.get("survival") == null && tp.list().isEmpty(), "template delete");

    // --- Maps
    check(MapInstaller.check("https://www.dropbox.com/s/abc/map.zip?dl=0").endsWith("dl=1"), "dropbox dl=1");
    check(err(() -> MapInstaller.check("http://x.de/a.zip")) != null, "http rejected");
    check(err(() -> MapInstaller.check("https://x.de/a.zip\"; rm")) != null, "quote rejected");
    Path z = Files.createTempFile("map", ".zip");
    zip(z, Map.of("MyMap/level.dat", "L", "MyMap/region/r.0.0.mca", "R", "MyMap/sub/level.dat", "X", "README.txt", "hi"));
    Path s2 = Files.createTempDirectory("s2");
    Files.createDirectories(s2.resolve("world")); Files.writeString(s2.resolve("world/old.txt"), "o");
    MapInstaller.extractWorld(z, s2);
    check(Files.readString(s2.resolve("world/level.dat")).equals("L") && Files.exists(s2.resolve("world/region/r.0.0.mca")), "map extracted shallowest level.dat");
    check(!Files.exists(s2.resolve("world/old.txt")), "old world moved");
    try (var st = Files.list(s2)) { check(st.anyMatch(p -> p.getFileName().toString().startsWith("world.old-")), "world.old-* kept"); }
    Path z2 = Files.createTempFile("evil", ".zip");
    zip(z2, Map.of("level.dat", "L", "../../evil.txt", "E"));
    Path s3 = Files.createTempDirectory("s3");
    try { MapInstaller.extractWorld(z2, s3); } catch (Exception e) { }
    check(!Files.exists(s3.getParent().resolve("evil.txt")) && !Files.exists(s3.resolve("evil.txt")), "zip slip blocked");
    Path z3 = Files.createTempFile("nolevel", ".zip");
    zip(z3, Map.of("foo.txt", "x"));
    check(err(() -> { try { MapInstaller.extractWorld(z3, Files.createTempDirectory("s4")); } catch (java.io.IOException e) { throw new RuntimeException(e); } }) != null, "no level.dat -> error");

    // --- Plugin-Browser
    List<PluginBrowser.Hit> hits = PluginBrowser.parseHits("{\"hits\":[{\"slug\":\"worldedit\",\"title\":\"WorldEdit\",\"description\":\"" + "x".repeat(200) + "\",\"downloads\":12345}]}");
    check(hits.size() == 1 && hits.get(0).slug().equals("worldedit") && hits.get(0).downloads() == 12345 && hits.get(0).description().length() <= 120, "parseHits");
    ManagedServer pp = new ManagedServer("p", ServerType.PAPER, "1.21.4", "2G", "o", 1);
    ManagedServer fb = new ManagedServer("f", ServerType.FABRIC, "1.21.4", "2G", "o", 1);
    check(PluginBrowser.usesPlugins(pp) && PluginBrowser.folder(pp).equals("plugins"), "paper -> plugins");
    check(!PluginBrowser.usesPlugins(fb) && PluginBrowser.folder(fb).equals("mods") && PluginBrowser.loaders(fb).contains("fabric"), "fabric -> mods");
    check(PluginBrowser.installed(lf, pp).equals(List.of("a.jar")), "installed list");
    check(err(() -> { try { PluginBrowser.remove(lf, pp, "../server.properties"); } catch (java.io.IOException e) { throw new RuntimeException(e); } }) != null, "remove path guard");
    check(PluginBrowser.remove(lf, pp, "a.jar") && PluginBrowser.installed(lf, pp).isEmpty(), "remove plugin");

    // --- Version aus latest.log (Fabric, LATEST)
    ManagedServer fl = new ManagedServer("v", ServerType.FABRIC, "LATEST", "2G", "o", 1);
    Path vroot = Files.createTempDirectory("vroot"); Path vd = Files.createDirectories(vroot.resolve("v/logs")).getParent();
    ServerFiles.Local vf = new ServerFiles.Local(vroot);
    Files.writeString(vd.resolve("logs/latest.log"), "[12:00:00] [Server thread/INFO]: Starting minecraft server version 26.3\n");
    check(PluginBrowser.gameVersion(fl, vf).equals("26.3"), "version from latest.log");
    Files.writeString(vd.resolve("version_history.json"), "{\"currentVersion\":\"git-Paper-1 (MC: 1.21.4)\"}");
    check(PluginBrowser.gameVersion(fl, vf).equals("1.21.4"), "version_history wins");

    // --- NetworkState: Immer an / Neustart / Discord-Verknüpfung
    Path sf = Files.createTempDirectory("st").resolve("state.json");
    NetworkState ns = NetworkState.load(sf, new SelfTest3.NullLogger());
    ns.setAlwaysOn("survival", true); ns.setRestartTime("05:00"); ns.link("123", "Florian");
    NetworkState ns2 = NetworkState.load(sf, new SelfTest3.NullLogger());
    check(ns2.isAlwaysOn("survival") && "05:00".equals(ns2.restartTime()) && "Florian".equals(ns2.linkedMinecraftName("123")), "state persists");
    ns2.setAlwaysOn("survival", false); ns2.setRestartTime(null); ns2.unlink("123");
    NetworkState ns3 = NetworkState.load(sf, new SelfTest3.NullLogger());
    check(!ns3.isAlwaysOn("survival") && ns3.restartTime() == null && ns3.linkedMinecraftName("123") == null, "state cleared");

    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }
}
