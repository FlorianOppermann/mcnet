package de.oppermann.mcnet.stats;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.util.UserException;
import de.oppermann.mcnet.web.WebResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Spielerstatistik im Web: JSON-API (Dashboard und öffentliche Seite) und die Dateien der Seite unter /stats/. */
public final class GameStatsWeb {

  private final GameStats gameStats;

  GameStatsWeb(GameStats gameStats) {
    this.gameStats = gameStats;
  }

  /** Antwort für /stats/api/… (öffentlich) und /api/gamestats/… (Dashboard). */
  public WebResponse api(String op, Map<String, String> q) {
    try {
      return switch (op) {
        case "meta" -> WebResponse.json(gameStats.meta());
        case "highlights" -> WebResponse.json(Map.of("rows", gameStats.highlights("week".equals(q.get("period")))));
        case "top" -> {
          String server = q.get("server");
          if (server != null && (server.isBlank() || server.equals("*"))) {
            server = null;
          }
          boolean weekly = "week".equals(q.get("period"));
          int n = 25;
          try {
            n = Math.max(1, Math.min(100, Integer.parseInt(q.getOrDefault("n", "25"))));
          } catch (NumberFormatException e) {
            // Standard
          }
          String metric = Metrics.alias(q.getOrDefault("metric", Metrics.PLAYTIME));
          Metric m = Metrics.metric(metric);
          Map<String, Object> out = new LinkedHashMap<>();
          out.put("metric", m.json());
          out.put("server", server == null ? "*" : server);
          out.put("period", weekly ? "week" : "total");
          out.put("rows", gameStats.top(metric, server, weekly, n).stream().map(GameStats.Row::json).toList());
          yield WebResponse.json(out);
        }
        case "player" -> {
          String name = q.get("name");
          Map<String, Object> p = name == null ? null : gameStats.profile(name);
          yield p == null ? WebResponse.error(404, I18n.tr("gamestatsweb.spieler_unbekannt")) : WebResponse.json(p);
        }
        default -> WebResponse.error(404, I18n.tr("gamestatsweb.nicht_gefunden"));
      };
    } catch (UserException e) {
      return WebResponse.error(400, e.getMessage());
    }
  }

  /** Öffentliche Seite unter /stats/ auf dem Karten-Port. */
  public WebResponse servePublic(String path, Map<String, String> q) throws IOException {
    if (!gameStats.publicPage()) {
      return WebResponse.error(404, I18n.tr("gamestatsweb.statistik_seite_ist_ausgeschaltet"));
    }
    if (path.equals("/stats")) {
      WebResponse r = new WebResponse();
      r.status = 302;
      r.headers.put("Location", "/stats/");
      return r;
    }
    if (path.startsWith("/stats/api/")) {
      return api(path.substring("/stats/api/".length()), q);
    }
    String f = switch (path) {
      case "/stats/" -> "index.html";
      case "/stats/stats.js" -> "stats.js";
      case "/stats/stats.css" -> "stats.css";
      default -> null;
    };
    if (f == null) {
      return WebResponse.error(404, I18n.tr("gamestatsweb.nicht_gefunden"));
    }
    try (java.io.InputStream in = GameStats.class.getResourceAsStream("/stats/" + f)) {
      if (in == null) {
        return WebResponse.error(404, I18n.tr("gamestatsweb.nicht_gefunden"));
      }
      WebResponse r = new WebResponse();
      r.body = in.readAllBytes();
      r.type = f.endsWith(".html") ? "text/html; charset=utf-8"
          : f.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8";
      return r;
    }
  }

  static String decode(String s) {
    return s == null ? null : URLDecoder.decode(s, StandardCharsets.UTF_8);
  }
}
