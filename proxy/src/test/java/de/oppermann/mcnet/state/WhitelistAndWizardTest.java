package de.oppermann.mcnet.state;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.command.CommandSource;
import de.oppermann.mcnet.command.CreateWizard;
import de.oppermann.mcnet.command.McCommand;
import de.oppermann.mcnet.config.Settings;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.testsupport.TestSupport;
import de.oppermann.mcnet.util.UserException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WhitelistAndWizardTest {
  static final List<String> out = new ArrayList<>();
  static CommandSource console = new CommandSource() { public void sendRichMessage(String m) { out.add(m); } public com.velocitypowered.api.permission.Tristate getPermissionValue(String p) { return com.velocitypowered.api.permission.Tristate.TRUE; } };
  static String last() { return out.isEmpty() ? "" : out.get(out.size() - 1); }

  @Test
  void whitelistAndCreateWizard() throws Exception {
    Path dir = Files.createTempDirectory("st");
    org.slf4j.Logger log = TestSupport.LOG;
    NetworkState st = NetworkState.load(dir.resolve("state.json"), log);
    assertTrue(!st.whitelistOn(), "whitelist default off");
    st.whitelistAdd("Bob"); st.setWhitelistOn(true); st.addAdmin("Alice");
    UUID u = UUID.randomUUID();
    assertTrue(st.isWhitelisted("bob", u), "match by name fills uuid");
    assertTrue(st.isWhitelisted("Bobby", u), "rename via uuid");
    assertTrue(st.whitelistNames().equals(List.of("Bobby")), "renamed entry " + st.whitelistNames());
    assertTrue(!st.isWhitelisted("Mallory", UUID.randomUUID()), "stranger rejected");
    NetworkState st2 = NetworkState.load(dir.resolve("state.json"), log);
    assertTrue(st2.whitelistOn() && st2.isExtraAdmin("alice") && st2.whitelistNames().equals(List.of("Bobby")), "persisted " + Files.readString(dir.resolve("state.json")));

    Settings base = Settings.fromMap(Map.of("VELOCITY_FORWARDING_SECRET","x","MCNET_HOST_SERVERS_DIR","/opt/x","MCNET_ADMINS","PixHD"));
    ServerManager mgr = new ServerManager(null, null, log, st.applyTo(base));
    McCommand mc = new McCommand(null, mgr, st, base);
    mc.dispatch(console, new String[]{"set", "maxram", "8G"});
    mc.dispatch(console, new String[]{"set", "defaultram", "3G"});
    mc.dispatch(console, new String[]{"set", "maxrunning", "3"});
    mc.dispatch(console, new String[]{"set", "idle", "15"});
    assertTrue(mgr.settings().maxRamMb() == 8192 && mgr.settings().defaultRam().equals("3G") && mgr.settings().maxRunning() == 3 && mgr.settings().idleMinutes() == 15, "live settings applied " + mgr.settings());
    mc.dispatch(console, new String[]{"set", "defaultram", "16G"});
    assertTrue(last().contains("zwischen 512M und maxram"), "defaultram > maxram rejected: " + last());
    Settings reloaded = NetworkState.load(dir.resolve("state.json"), log).applyTo(base);
    assertTrue(reloaded.maxRamMb() == 8192 && reloaded.defaultRam().equals("3G"), "settings persisted");
    mc.dispatch(console, new String[]{"admins", "remove", "PixHD"});
    assertTrue(last().contains(".env"), "env admin not removable");
    mc.dispatch(console, new String[]{"whitelist", "add", "bad name!"});
    assertTrue(last().contains("gültiger Minecraft-Name"), "invalid player name");
    mc.dispatch(console, new String[]{"motd", "<aqua>Hallo", "Welt"});
    assertTrue("<aqua>Hallo Welt".equals(st.motd()), "motd set");

    CreateWizard.Draft d = new CreateWizard.Draft("2G");
    d.set("name", "SkyBlock"); d.set("type", "fabric"); d.set("version", "1.21.4"); d.set("seed", "123");
    assertTrue(String.join(" ", d.toCreateArgs()).equals("create skyblock fabric 1.21.4 ram=2G mode=survival difficulty=normal level=normal seed=123"), "wizard args " + String.join(" ", d.toCreateArgs()));
    try { d.set("version", "1.26.3"); assertTrue(false, "wizard rejects 1.26.3"); } catch (UserException e) { assertTrue(true, "wizard rejects 1.26.3"); }
    List<String> lines = CreateWizard.render(d, mgr.settings());
    assertTrue(lines.stream().anyMatch(l -> l.contains("/mc wizard type paper")) && lines.stream().anyMatch(l -> l.contains("<green><b>[fabric]")), "wizard render");
  }
}
