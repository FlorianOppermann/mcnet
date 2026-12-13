package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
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

/** /map und /mc livemap: Link zur Live-Karte, Spieler ein-/ausblenden, Karte neu zeichnen. */
public final class MapCommands {

  private final McCommand mc;
  private final ServerManager mgr;
  private final NetworkState state;

  MapCommands(McCommand mc) {
    this.mc = mc;
    this.mgr = mc.mgr;
    this.state = mc.state;
  }

  /** /mc livemap [server on|off|render] */
  void liveMap(CommandSource src, String[] a) {
    LiveMap m = mc.map();
    if (a.length < 3) {
      List<String> on = state.liveMaps();
      src.sendRichMessage(Msg.info("Live-Karte für: <white>" + (on.isEmpty() ? "–" : String.join(", ", on)) + "</white>"));
      String url = m.url();
      src.sendRichMessage(Msg.info("Adresse: " + (url == null ? "<gray>noch unbekannt (MCNET_MAP_URL setzen)</gray>"
          : "<click:open_url:'" + url + "'><aqua>" + url + "</aqua></click>")));
      src.sendRichMessage(Msg.info("Ändern: /mc livemap \\<server> on|off · neu malen: … render · prüfen: … info"));
      return;
    }
    String name = a[1].toLowerCase(Locale.ROOT);
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException("Server '" + name + "' gibt es nicht.");
    }
    switch (a[2].toLowerCase(Locale.ROOT)) {
      case "on", "an" -> {
        if (!state.setLiveMap(name, true)) {
          src.sendRichMessage(Msg.info(name + " hat schon eine Live-Karte."));
          return;
        }
        src.sendRichMessage(Msg.ok("Live-Karte für " + name + " ist an. Sie wird jetzt im Hintergrund gemalt – "
            + "das dauert bei großen Welten eine Weile."));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok("Karte fertig: " + Msg.esc(done))));
      }
      case "off", "aus" -> {
        if (!state.setLiveMap(name, false)) {
          src.sendRichMessage(Msg.info(name + " hat keine Live-Karte."));
          return;
        }
        m.clear(name);
        src.sendRichMessage(Msg.ok("Live-Karte für " + name + " ist aus, der Zwischenspeicher gelöscht."));
      }
      case "info", "status" -> {
        src.sendRichMessage(Msg.info("Live-Karte " + name + " wird geprüft …"));
        java.util.concurrent.CompletableFuture.runAsync(() -> {
          for (String line : m.diagnose(s)) {
            src.sendRichMessage(Msg.info(Msg.esc(line)));
          }
        });
      }
      case "render", "neu" -> {
        if (!state.hasLiveMap(name)) {
          throw new UserException("Erst einschalten: /mc livemap " + name + " on");
        }
        m.clear(name);
        state.setLiveMap(name, true);
        src.sendRichMessage(Msg.ok("Karte von " + name + " wird komplett neu gemalt."));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok("Karte fertig: " + Msg.esc(done))));
      }
      default -> throw new UserException("on, off, render oder info?");
    }
  }

  /** /map – Link zur Karte; /map hide|show. Für alle Spieler. */
  public SimpleCommand mapCommand() {
    McCommand self = mc;
    return new SimpleCommand() {
      @Override
      public void execute(Invocation inv) {
        CommandSource src = inv.source();
        String[] a = inv.arguments();
        LiveMap m = self.mapRef;
        if (m == null) {
          src.sendRichMessage(Msg.error("Die Live-Karte ist ausgeschaltet."));
          return;
        }
        String op = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (src instanceof Player p && (op.equals("hide") || op.equals("verstecken") || op.equals("show")
            || op.equals("zeigen"))) {
          boolean hide = op.equals("hide") || op.equals("verstecken");
          self.state.setMapHidden(p.getUsername(), hide);
          p.sendRichMessage(Msg.ok(hide ? "Du bist auf der Live-Karte jetzt unsichtbar. Zurück mit /map show."
              : "Du bist auf der Live-Karte wieder zu sehen."));
          return;
        }
        String url = m.url();
        List<String> on = self.state.liveMaps();
        if (url == null || on.isEmpty()) {
          src.sendRichMessage(Msg.info(on.isEmpty() ? "Noch hat kein Server eine Live-Karte."
              : "Die Adresse der Karte ist noch nicht eingerichtet."));
          return;
        }
        String here = src instanceof Player p ? p.getCurrentServer().map(c -> c.getServerInfo().getName())
            .filter(on::contains).orElse(null) : null;
        String link = url + (here == null ? "" : "#" + here);
        src.sendRichMessage(Msg.info("Live-Karte: <click:open_url:'" + link + "'><aqua><u>" + Msg.esc(link)
            + "</u></aqua></click>"));
        src.sendRichMessage(Msg.info("<gray>Karten für: " + String.join(", ", on)
            + (src instanceof Player p && self.state.mapHidden(p.getUsername()) ? " · du bist versteckt (/map show)"
                : " · /map hide versteckt dich") + "</gray>"));
      }

      @Override
      public List<String> suggest(Invocation inv) {
        return inv.arguments().length <= 1 ? CommandSupport.filter(List.of("hide", "show"),
            inv.arguments().length == 0 ? "" : inv.arguments()[0]) : List.of();
      }
    };
  }
}
