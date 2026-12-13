package de.oppermann.mcnet;

import com.velocitypowered.api.command.CommandSource;
import de.oppermann.mcnet.command.CreateWizard;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.*;
import java.util.*;

public class SelfTest3 {
  static int fails = 0;
  static void check(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fails++; }
  static final List<String> out = new ArrayList<>();
  static CommandSource console = new CommandSource() { public void sendRichMessage(String m) { out.add(m); } public com.velocitypowered.api.permission.Tristate getPermissionValue(String p) { return com.velocitypowered.api.permission.Tristate.TRUE; } };
  static String last() { return out.isEmpty() ? "" : out.get(out.size() - 1); }

  public static void main(String[] a) throws Exception {
    Path dir = Files.createTempDirectory("st");
    NullLogger log = new NullLogger();
    NetworkState st = NetworkState.load(dir.resolve("state.json"), log);
    check(!st.whitelistOn(), "whitelist default off");
    st.whitelistAdd("Bob"); st.setWhitelistOn(true); st.addAdmin("Alice");
    UUID u = UUID.randomUUID();
    check(st.isWhitelisted("bob", u), "match by name fills uuid");
    check(st.isWhitelisted("Bobby", u), "rename via uuid");
    check(st.whitelistNames().equals(List.of("Bobby")), "renamed entry " + st.whitelistNames());
    check(!st.isWhitelisted("Mallory", UUID.randomUUID()), "stranger rejected");
    NetworkState st2 = NetworkState.load(dir.resolve("state.json"), log);
    check(st2.whitelistOn() && st2.isExtraAdmin("alice") && st2.whitelistNames().equals(List.of("Bobby")), "persisted " + Files.readString(dir.resolve("state.json")));

    Settings base = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET","x","MCNET_HOST_SERVERS_DIR","/opt/x","MCNET_ADMINS","PixHD"));
    ServerManager mgr = new ServerManager(null, null, log, st.applyTo(base));
    McCommand mc = new McCommand(null, mgr, st, base);
    mc.dispatch(console, new String[]{"set", "maxram", "8G"});
    mc.dispatch(console, new String[]{"set", "defaultram", "3G"});
    mc.dispatch(console, new String[]{"set", "maxrunning", "3"});
    mc.dispatch(console, new String[]{"set", "idle", "15"});
    check(mgr.settings().maxRamMb() == 8192 && mgr.settings().defaultRam().equals("3G") && mgr.settings().maxRunning() == 3 && mgr.settings().idleMinutes() == 15, "live settings applied " + mgr.settings());
    mc.dispatch(console, new String[]{"set", "defaultram", "16G"});
    check(last().contains("zwischen 512M und maxram"), "defaultram > maxram rejected: " + last());
    Settings reloaded = NetworkState.load(dir.resolve("state.json"), log).applyTo(base);
    check(reloaded.maxRamMb() == 8192 && reloaded.defaultRam().equals("3G"), "settings persisted");
    mc.dispatch(console, new String[]{"admins", "remove", "PixHD"});
    check(last().contains(".env"), "env admin not removable");
    mc.dispatch(console, new String[]{"whitelist", "add", "bad name!"});
    check(last().contains("gültiger Minecraft-Name"), "invalid player name");
    mc.dispatch(console, new String[]{"motd", "<aqua>Hallo", "Welt"});
    check("<aqua>Hallo Welt".equals(st.motd()), "motd set");

    CreateWizard.Draft d = new CreateWizard.Draft("2G");
    d.set("name", "SkyBlock"); d.set("type", "fabric"); d.set("version", "1.21.4"); d.set("seed", "123");
    check(String.join(" ", d.toCreateArgs()).equals("create skyblock fabric 1.21.4 ram=2G mode=survival difficulty=normal level=normal seed=123"), "wizard args " + String.join(" ", d.toCreateArgs()));
    try { d.set("version", "1.26.3"); check(false, "wizard rejects 1.26.3"); } catch (UserException e) { check(true, "wizard rejects 1.26.3"); }
    List<String> lines = CreateWizard.render(d, mgr.settings());
    check(lines.stream().anyMatch(l -> l.contains("/mc wizard type paper")) && lines.stream().anyMatch(l -> l.contains("<green><b>[fabric]")), "wizard render");
    System.out.println(fails == 0 ? "ALL OK" : fails + " FAILURES"); System.exit(fails);
  }

  public static class NullLogger implements org.slf4j.Logger {
    public void info(String m) {} public void debug(String m) {} public void warn(String m) {} public void warn(String m, Throwable t) {}
    public void error(String m) { System.out.println("ERR " + m); } public void error(String m, Throwable t) { System.out.println("ERR " + m + " " + t); }
  }
}
