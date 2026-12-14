package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.util.List;
import java.util.Locale;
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
      src.sendRichMessage(Msg.info(I18n.tr("mapcommands.live_karte_fuer", "value", (on.isEmpty() ? "–" : String.join(", ", on)))));
      String url = m.url();
      src.sendRichMessage(Msg.info(I18n.tr("mapcommands.adresse", "value", (url == null ? I18n.tr("mapcommands.noch_unbekannt_mcnet_map_url")
          : I18n.tr("mapcommands.text", "url", url, "url2", url)))));
      src.sendRichMessage(Msg.info(I18n.tr("mapcommands.aendern_mc_livemap_on_off")));
      return;
    }
    String name = a[1].toLowerCase(Locale.ROOT);
    ManagedServer s = mgr.get(name);
    if (s == null) {
      throw new UserException(I18n.tr("mapcommands.server_gibt_es_nicht", "name", name));
    }
    switch (a[2].toLowerCase(Locale.ROOT)) {
      case "on", "an" -> {
        if (!state.setLiveMap(name, true)) {
          src.sendRichMessage(Msg.info(I18n.tr("mapcommands.hat_schon_live_karte", "name", name)));
          return;
        }
        src.sendRichMessage(Msg.ok(I18n.tr("mapcommands.live_karte_fuer_ist_an", "name", name)));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok(I18n.tr("mapcommands.karte_fertig", "done", Msg.esc(done)))));
      }
      case "off", "aus" -> {
        if (!state.setLiveMap(name, false)) {
          src.sendRichMessage(Msg.info(I18n.tr("mapcommands.hat_keine_live_karte", "name", name)));
          return;
        }
        m.clear(name);
        src.sendRichMessage(Msg.ok(I18n.tr("mapcommands.live_karte_fuer_ist_aus", "name", name)));
      }
      case "info", "status" -> {
        src.sendRichMessage(Msg.info(I18n.tr("mapcommands.live_karte_wird_geprueft", "name", name)));
        java.util.concurrent.CompletableFuture.runAsync(() -> {
          for (String line : m.diagnose(s)) {
            src.sendRichMessage(Msg.info(Msg.esc(line)));
          }
        });
      }
      case "render", "neu" -> {
        if (!state.hasLiveMap(name)) {
          throw new UserException(I18n.tr("mapcommands.erst_einschalten_mc_livemap_on", "name", name));
        }
        m.clear(name);
        state.setLiveMap(name, true);
        src.sendRichMessage(Msg.ok(I18n.tr("mapcommands.karte_von_wird_komplett_neu", "name", name)));
        m.prerender(s, done -> src.sendRichMessage(Msg.ok(I18n.tr("mapcommands.karte_fertig", "done", Msg.esc(done)))));
      }
      default -> throw new UserException(I18n.tr("mapcommands.on_off_render_oder_info"));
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
          src.sendRichMessage(Msg.error(I18n.tr("mapcommands.live_karte_ist_ausgeschaltet")));
          return;
        }
        String op = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "";
        if (src instanceof Player p && (op.equals("hide") || op.equals("verstecken") || op.equals("show")
            || op.equals("zeigen"))) {
          boolean hide = op.equals("hide") || op.equals("verstecken");
          self.state.setMapHidden(p.getUsername(), hide);
          p.sendRichMessage(Msg.ok(hide ? I18n.tr("mapcommands.du_bist_auf_live_karte")
              : I18n.tr("mapcommands.du_bist_auf_live_karte_2")));
          return;
        }
        String url = m.url();
        List<String> on = self.state.liveMaps();
        if (url == null || on.isEmpty()) {
          src.sendRichMessage(Msg.info(on.isEmpty() ? I18n.tr("mapcommands.noch_hat_kein_server_live")
              : I18n.tr("mapcommands.adresse_karte_ist_noch_nicht")));
          return;
        }
        String here = src instanceof Player p ? p.getCurrentServer().map(c -> c.getServerInfo().getName())
            .filter(on::contains).orElse(null) : null;
        String link = url + (here == null ? "" : "#" + here);
        src.sendRichMessage(Msg.info(I18n.tr("mapcommands.live_karte", "link", link, "link2", Msg.esc(link))));
        src.sendRichMessage(Msg.info(I18n.tr("mapcommands.karten_fuer", "join", String.join(", ", on), "value", (src instanceof Player p && self.state.mapHidden(p.getUsername()) ? I18n.tr("mapcommands.du_bist_versteckt_map_show")
                : I18n.tr("mapcommands.map_hide_versteckt_dich")))));
      }

      @Override
      public List<String> suggest(Invocation inv) {
        return inv.arguments().length <= 1 ? CommandSupport.filter(List.of("hide", "show"),
            inv.arguments().length == 0 ? "" : inv.arguments()[0]) : List.of();
      }
    };
  }
}
