package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.server.ServerType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Tab-Vervollständigung für /mc und die Kurzbefehle. */
final class TabCompletion {

  private final McCommand mc;

  TabCompletion(McCommand mc) {
    this.mc = mc;
  }

  public List<String> suggest(SimpleCommand.Invocation inv) {
    String[] a = inv.arguments();
    CommandSource src = inv.source();
    if (a.length <= 1) {
      List<String> subs = new ArrayList<>(McCommand.PUBLIC_SUBS);
      if (mc.isStaff(src)) {
        subs.addAll(McCommand.STAFF_SUBS);
      }
      if (mc.isAdmin(src)) {
        subs.addAll(McCommand.ADMIN_SUBS);
      }
      return CommandSupport.filter(subs, a.length == 0 ? "" : a[0]);
    }
    String sub = a[0].toLowerCase(Locale.ROOT);
    String last = a[a.length - 1];
    if (sub.equals("stats") || sub.equals("stat")) {
      return mc.statsCommands.suggestStats(src, a);
    }
    if (a.length == 2 && McCommand.NAME_SUBS.contains(sub)) {
      return CommandSupport.filter(mc.mgr.all().stream().map(s -> s.name).toList(), last);
    }
    if (sub.equals("create") && mc.isAdmin(src)) {
      if (a.length == 3) {
        List<String> types = new ArrayList<>();
        for (ServerType t : ServerType.values()) {
          types.add(t.id());
        }
        types.add("vanilla");
        return CommandSupport.filter(types, last);
      }
      List<String> opts = new ArrayList<>(List.of("ram=", "seed=", "mode=", "difficulty=",
          "level=", "modrinth=", "java=", "hardcore=", "pvp=", "view=", "maxplayers=",
          "pack=curseforge:", "pack=modrinth:", "loader=neoforge", "loader=forge", "loader=fabric"));
      if (a.length == 4) {
        opts.addAll(0, McCommand.VERSION_HINTS);
      }
      return CommandSupport.filter(opts, last);
    }
    if (sub.equals("rules") && a.length == 3) {
      List<String> o = new ArrayList<>(List.of("difficulty", "time", "weather"));
      de.oppermann.mcnet.server.GameRules.RULES.forEach(r -> o.add(r.id()));
      return CommandSupport.filter(o, last);
    }
    if (sub.equals("rules") && a.length == 4) {
      return CommandSupport.filter(switch (a[2].toLowerCase(java.util.Locale.ROOT)) {
        case "difficulty" -> de.oppermann.mcnet.server.GameRules.DIFFICULTIES;
        case "time" -> de.oppermann.mcnet.server.GameRules.TIMES;
        case "weather" -> de.oppermann.mcnet.server.GameRules.WEATHER;
        default -> List.of("true", "false");
      }, last);
    }
    if (sub.equals("delete") && a.length == 3) {
      return CommandSupport.filter(List.of("confirm"), last);
    }
    if (mc.isStaff(src) && McCommand.STAFF_SUBS.contains(sub)) {
      return suggestModeration(sub, a);
    }
    if (sub.equals("report") && a.length == 2) {
      return CommandSupport.filter(onlineNames(), last);
    }
    if (mc.isAdmin(src)) {
      if (sub.equals("maintenance") && a.length == 2) {
        List<String> o = new ArrayList<>(List.of("on", "off", "status"));
        o.addAll(mc.mgr.all().stream().map(s -> s.name).toList());
        return CommandSupport.filter(o, last);
      }
      if (sub.equals("pregen") && a.length == 3) {
        return CommandSupport.filter(List.of("stop"), last);
      }
      if (sub.equals("backup") && a.length == 3) {
        return CommandSupport.filter(List.of("list", "restore", "auto"), last);
      }
      if (sub.equals("backup") && a.length == 4 && a[2].equalsIgnoreCase("auto")) {
        return CommandSupport.filter(List.of("on", "off"), last);
      }
      if (sub.equals("backups") && a.length == 2) {
        return CommandSupport.filter(List.of("schedule", "node", "now"), last);
      }
      if (sub.equals("backups") && a.length == 3 && a[1].equalsIgnoreCase("node")) {
        List<String> ns = new ArrayList<>(List.of("default"));
        mc.mgr.nodes().all().forEach(n -> ns.add(n.name));
        return CommandSupport.filter(ns, last);
      }
      if (sub.equals("maintenance") && a.length == 3 && !CommandSupport.has(a, 1, "on", "off")) {
        return CommandSupport.filter(List.of("on", "off"), last);
      }
      if (sub.equals("maintenance") && ((a.length == 3 && CommandSupport.has(a, 1, "on")) || (a.length == 4 && CommandSupport.has(a, 2, "on")))) {
        return CommandSupport.filter(List.of("30m", "1h", "2h", "18:00"), last);
      }
      if (sub.equals("setup") && a.length == 2) {
        return CommandSupport.filter(List.of("show", "hide", "reset"), last);
      }
      if (sub.equals("livemap") && a.length == 2) {
        return CommandSupport.filter(mc.mgr.all().stream().map(s -> s.name).toList(), last);
      }
      if (sub.equals("livemap") && a.length == 3) {
        return CommandSupport.filter(List.of("on", "off", "render", "info"), last);
      }
      if (sub.equals("team") && a.length == 2) {
        return CommandSupport.filter(List.of("add", "remove", "list"), last);
      }
      if ((sub.equals("whitelist") || sub.equals("wl")) && a.length == 2) {
        return CommandSupport.filter(List.of("on", "off", "add", "remove", "list"), last);
      }
      if ((sub.equals("whitelist") || sub.equals("wl")) && a.length == 3 && a[1].equalsIgnoreCase("remove")) {
        return CommandSupport.filter(mc.state.whitelistNames(), last);
      }
      if (sub.equals("admins") && a.length == 2) {
        return CommandSupport.filter(List.of("add", "remove", "list"), last);
      }
      if (sub.equals("set") && a.length == 2) {
        return CommandSupport.filter(List.of("maxrunning", "defaultram", "maxram", "idle", "reserve", "restart", "address"), last);
      }
      if (sub.equals("chat") && a.length == 2) {
        return CommandSupport.filter(List.of("on", "off", "list"), last);
      }
      if (sub.equals("chat") && a.length == 3) {
        List<String> names = new ArrayList<>(mc.mgr.all().stream().map(s -> s.name).toList());
        names.add(mc.mgr.settings().lobbyServer());
        return CommandSupport.filter(names, last);
      }
      if (sub.equals("op") && a.length == 2) {
        return CommandSupport.filter(mc.mgr.all().stream().map(s -> s.name).toList(), last);
      }
    }
    return List.of();
  }

  List<String> onlineNames() {
    return mc.proxy.getAllPlayers().stream().map(Player::getUsername).toList();
  }

  /** Tab-Vervollständigung für /mc ban … und die Kurzbefehle. */
  List<String> suggestModeration(String sub, String[] a) {
    String last = a[a.length - 1];
    if (a.length == 2) {
      if (sub.equals("reports")) {
        return CommandSupport.filter(List.of("all", "close", "tp"), last);
      }
      return CommandSupport.filter(onlineNames(), last);
    }
    if (a.length == 3 && (sub.equals("ban") || sub.equals("mute"))) {
      return CommandSupport.filter(List.of("30m", "1h", "1d", "3d", "7d", "30d", I18n.tr("common.permanent")), last);
    }
    return List.of();
  }
}
