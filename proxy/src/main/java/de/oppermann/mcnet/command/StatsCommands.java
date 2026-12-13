package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.stats.GameStats;
import de.oppermann.mcnet.stats.PlaytimeStats;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** /stats und /mc stats: Profile, Ranglisten, öffentliche Statistik-Seite. */
public final class StatsCommands {

  private final McCommand mc;
  private final ServerManager mgr;

  StatsCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
  }

  /** Adresse der öffentlichen Statistik-Seite (null = keine Karte bzw. ausgeschaltet). */
  String statsUrl() {
    LiveMap m = mc.mapRef;
    GameStats gs = mgr.gameStats();
    String u = m == null ? null : m.url();
    return u == null || gs == null || !gs.publicPage() ? null : u.replaceFirst("map/$", "") + "stats/";
  }

  /**
   * /mc stats [spieler] – Profil; /mc stats top &lt;wert&gt; [server] [woche] – Rangliste;
   * /mc stats public on|off – öffentliche Seite (Admin).
   */
  void statsCmd(CommandSource src, String[] a) {
    PlaytimeStats st = mc.stats;
    if (st == null) {
      throw new UserException("Statistik ist nicht verfügbar.");
    }
    GameStats gs = mgr.gameStats();
    List<String> l = new ArrayList<>();
    String first = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "";
    if (first.equals("public") || first.equals("öffentlich")) {
      if (!mc.requireAdmin(src) || gs == null) {
        return;
      }
      if (a.length < 3) {
        throw new UserException("Benutzung: /mc stats public on|off – Statistik-Seite ist "
            + (gs.publicPage() ? "an" : "aus"));
      }
      boolean on = a[2].equalsIgnoreCase("on") || a[2].equalsIgnoreCase("an");
      gs.setPublicPage(on);
      gs.save();
      mc.audit(src, "stats", "public", on ? "on" : "off");
      String u = statsUrl();
      src.sendRichMessage(Msg.ok("Öffentliche Statistik-Seite ist jetzt " + (on ? "an" : "aus") + "."
          + (on && u != null ? " <click:open_url:'" + u + "'><aqua><u>" + Msg.esc(u) + "</u></aqua></click>" : "")));
      return;
    }
    if (first.equals("top") || first.equals("rang") || first.equals("bestenliste")) {
      if (gs == null) {
        throw new UserException("Spielerstatistik ist nicht verfügbar.");
      }
      String metric = GameStats.alias(a.length > 2 ? a[2] : "spielzeit");
      String server = null;
      boolean weekly = false;
      for (int i = 3; i < a.length; i++) {
        String x = a[i].toLowerCase(Locale.ROOT);
        if (x.equals("woche") || x.equals("week")) {
          weekly = true;
        } else if (x.equals("netz") || x.equals("netzwerk") || x.equals("alle") || x.equals("*")) {
          server = null;
        } else if (mgr.get(a[i]) != null || gs.servers().contains(a[i])) {
          server = a[i];
        } else {
          throw new UserException("Unbekannter Server '" + a[i] + "'. Benutzung: /mc stats top <wert> [server] [woche]");
        }
      }
      GameStats.Metric m = GameStats.metric(metric);
      l.add("<gold>" + m.label() + "</gold> <gray>· " + (server == null ? "Netzwerk" : Msg.esc(server))
          + " · " + (weekly ? "diese Woche" : "gesamt") + "</gray>");
      List<GameStats.Row> rows = gs.top(metric, server, weekly, 10);
      int rank = 1;
      for (GameStats.Row r : rows) {
        l.add(" <yellow>" + rank++ + ".</yellow> <white>" + Msg.esc(r.name()) + "</white> <gray>" + r.text() + "</gray>");
      }
      if (rows.isEmpty()) {
        l.add(" <gray>Noch keine Daten.</gray>");
      }
      CommandSupport.send(src, l);
      return;
    }
    String who = a.length > 1 ? a[1] : src instanceof Player p ? p.getUsername() : null;
    if (who != null && gs != null) {
      Map<String, Object> prof = gs.profile(who);
      if (prof == null) {
        l.add(Msg.info("Für " + Msg.esc(who) + " gibt es noch keine Statistik."));
      } else {
        l.add("<gold>" + Msg.esc(String.valueOf(prof.get("name"))) + "</gold> <gray>· gesamt (Platz) · diese Woche</gray>");
        for (Object o : Json.arr(prof.get("metrics"))) {
          Map<String, Object> e = Json.obj(o);
          if (!(e.get("total") instanceof Number t) || t.longValue() <= 0) {
            continue;
          }
          Object rank = e.get("rank");
          l.add("  <gray>" + e.get("label") + ":</gray> <white>" + e.get("totalText") + "</white>"
              + (rank instanceof Number rn && rn.intValue() > 0 ? " <yellow>#" + rn + "</yellow>" : "")
              + (e.get("week") instanceof Number w && w.longValue() > 0 ? " <dark_gray>·</dark_gray> <aqua>"
                  + e.get("weekText") + "</aqua>" : ""));
        }
      }
    } else if (who != null) {
      PlaytimeStats.PlayerStat ps = st.player(who);
      l.add(ps == null ? Msg.info("Für " + Msg.esc(who) + " gibt es noch keine Statistik.")
          : "<gold>" + Msg.esc(ps.name) + "</gold> <gray>· gespielt:</gray> <white>" + PlaytimeStats.duration(ps.total) + "</white>");
    }
    if (a.length <= 1) {
      l.add("<gold>Bestenliste</gold> <gray>(Spielzeit)</gray>");
      int rank = 1;
      for (Map.Entry<String, Long> e : st.top(5)) {
        l.add(" <yellow>" + rank++ + ".</yellow> <white>" + Msg.esc(e.getKey()) + "</white> <gray>"
            + PlaytimeStats.duration(e.getValue()) + "</gray>");
      }
      l.add("<gray>Mehr: /stats top <wert> [server] [woche] – Werte: " + String.join(", ", GameStats.ALIASES) + "</gray>");
    }
    String u = statsUrl();
    if (u != null) {
      l.add("<gray>Alle Ranglisten:</gray> <click:open_url:'" + u + "'><aqua><u>" + Msg.esc(u) + "</u></aqua></click>");
    }
    CommandSupport.send(src, l);
  }

  /** /stats – Kurzform von /mc stats für alle. */
  public static final class StatsCommand implements SimpleCommand {
    private final McCommand parent;

    public StatsCommand(McCommand parent) {
      this.parent = parent;
    }

    @Override
    public void execute(Invocation inv) {
      String[] args = new String[inv.arguments().length + 1];
      args[0] = "stats";
      System.arraycopy(inv.arguments(), 0, args, 1, inv.arguments().length);
      parent.dispatch(inv.source(), args);
    }

    @Override
    public List<String> suggest(Invocation inv) {
      String[] args = new String[Math.max(1, inv.arguments().length) + 1];
      args[0] = "stats";
      if (inv.arguments().length == 0) {
        args[1] = "";
      } else {
        System.arraycopy(inv.arguments(), 0, args, 1, inv.arguments().length);
      }
      return parent.statsCommands().suggestStats(inv.source(), args);
    }
  }

  public List<String> suggestStats(CommandSource src, String[] a) {
    String last = a[a.length - 1];
    GameStats gs = mgr.gameStats();
    if (a.length == 2) {
      List<String> o = new ArrayList<>(List.of("top"));
      if (mc.isAdmin(src)) {
        o.add("public");
      }
      o.addAll(mc.onlineNames());
      return CommandSupport.filter(o, last);
    }
    if (a[1].equalsIgnoreCase("top")) {
      if (a.length == 3) {
        return CommandSupport.filter(GameStats.ALIASES, last);
      }
      List<String> o = new ArrayList<>(List.of("woche"));
      if (gs != null) {
        o.addAll(gs.servers());
      }
      return CommandSupport.filter(o, last);
    }
    if (a[1].equalsIgnoreCase("public") && a.length == 3 && mc.isAdmin(src)) {
      return CommandSupport.filter(List.of("on", "off"), last);
    }
    return List.of();
  }
}
