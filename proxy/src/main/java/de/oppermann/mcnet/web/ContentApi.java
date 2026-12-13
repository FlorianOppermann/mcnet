package de.oppermann.mcnet.web;

import de.oppermann.mcnet.backup.BackupService;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.content.ModpackCreator;
import de.oppermann.mcnet.content.PluginPacks;
import de.oppermann.mcnet.map.LiveMap;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.stats.GameStats;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;

/** Dashboard-API für Inhalte: Backups, Plugin-Pakete, Modpack-Ersteller, Spielerstatistik. */
final class ContentApi {

  private final Web web;

  ContentApi(Web web) {
    this.web = web;
  }

  /** Dashboard: GET ?op=meta|top|player (wie die öffentliche Seite), POST {public: bool}. */
  WebResponse gameStatsApi(WebRequest req) throws IOException {
    GameStats gs = web.gameStats;
    if (gs == null) {
      return WebResponse.error(503, "Spielerstatistik ist noch nicht bereit.");
    }
    if (req.method.equals("POST")) {
      Map<String, Object> b = req.json();
      boolean on = Boolean.TRUE.equals(b.get("public"));
      gs.setPublicPage(on);
      gs.save();
      web.rec(req.user, "stats", "public", on ? "on" : "off");
      return WebResponse.json(Map.of("public", on));
    }
    String op = req.q("op") == null ? "meta" : req.q("op");
    WebResponse r = gs.api(op, req.query);
    if (r.status == 200 && op.equals("meta") && r.body != null) {
      Map<String, Object> m = new LinkedHashMap<>(Json.obj(Json.parse(new String(r.body, java.nio.charset.StandardCharsets.UTF_8))));
      LiveMap lm = web.map;
      String u = lm == null ? null : lm.url();
      if (u != null) {
        m.put("publicUrl", u.replaceFirst("map/$", "") + "stats/");
      }
      return WebResponse.json(m);
    }
    return r;
  }

  /** GET: Einstellungen (ohne server) bzw. Backups eines Servers. Ändern läuft über /mc backup(s). */
  WebResponse backups(WebRequest req) throws IOException {
    BackupService b = web.mgr.backups();
    if (b == null) {
      return WebResponse.error(503, "Backups sind noch nicht bereit.");
    }
    String name = req.q("server");
    if (name == null || name.isBlank()) {
      return WebResponse.json(b.status());
    }
    ManagedServer s = web.serverApi.server(req);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("server", s.name);
    out.put("auto", !web.mgr.netState().backupExcluded(s.name));
    out.put("backups", b.list(s.name).stream().map(BackupService.Entry::json).toList());
    return WebResponse.json(out);
  }

  /** GET: Katalog bzw. Stand eines Servers; POST: eigenes Paket speichern/löschen. An/aus über /mc packs. */
  WebResponse packs(WebRequest req) throws IOException {
    PluginPacks pk = web.mgr.packs();
    if (pk == null) {
      return WebResponse.error(503, "Pakete sind noch nicht bereit.");
    }
    if (req.method.equals("POST")) {
      Map<String, Object> b = req.json();
      String op = Json.str(b, "op");
      if ("delete".equals(op)) {
        pk.deleteCustom(Json.str(b, "id"));
        web.rec(req.user, "pack delete", null, Json.str(b, "id"));
        return WebResponse.json(Map.of("ok", true));
      }
      List<String> slugs = new ArrayList<>();
      for (Object o : Json.arr(b.get("slugs"))) {
        slugs.add(String.valueOf(o));
      }
      String id = Json.str(b, "id");
      PluginPacks.Pack p = pk.saveCustom(Json.str(b, "name"), Json.str(b, "description"), slugs,
          id == null || id.isBlank() ? null : id);
      web.rec(req.user, "pack save", null, p.id() + ": " + String.join(", ", p.items().get("any")));
      return WebResponse.json(p.json());
    }
    String name = req.q("server");
    Map<String, Object> out = new LinkedHashMap<>();
    if (name == null || name.isBlank()) {
      out.put("packs", pk.all().stream().map(PluginPacks.Pack::json).toList());
      return WebResponse.json(out);
    }
    ManagedServer s = web.serverApi.server(req);
    java.util.Set<String> on = web.mgr.netState().serverPacks(s.name);
    List<Object> list = new ArrayList<>();
    for (PluginPacks.Pack p : pk.all()) {
      Map<String, Object> m = p.json();
      m.put("enabled", on.contains(p.id()));
      m.put("here", PluginPacks.itemsFor(p, s));
      list.add(m);
    }
    out.put("platform", PluginPacks.platform(s));
    out.put("packs", list);
    out.put("installed", web.mgr.netState().packFiles(s.name));
    out.put("running", s.running);
    return WebResponse.json(out);
  }

  /** Modpack-Ersteller: GET Stand · POST {op,…} · PUT/DELETE Config-Dateien (&path=config/…). */
  WebResponse modpack(WebRequest req) throws IOException {
    ModpackCreator mp = web.modpacks;
    if (mp == null) {
      return WebResponse.error(503, "Modpack-Ersteller ist noch nicht bereit.");
    }
    ManagedServer s = web.serverApi.server(req);
    switch (req.method) {
      case "GET" -> {
        return WebResponse.json(mp.view(s.name));
      }
      case "PUT" -> {
        mp.putConfig(s.name, req.q("path"), req.body, 512 * 1024);
        web.rec(req.user, "modpack config", s.name, req.q("path"));
        return WebResponse.json(mp.view(s.name));
      }
      case "DELETE" -> {
        mp.deleteConfig(s.name, req.q("path"));
        web.rec(req.user, "modpack config delete", s.name, req.q("path"));
        return WebResponse.json(mp.view(s.name));
      }
      case "POST" -> {
        Map<String, Object> b = req.json();
        String op = String.valueOf(b.getOrDefault("op", ""));
        String project = Json.str(b, "project");
        Map<String, Object> out = new LinkedHashMap<>();
        switch (op) {
          case "search" -> out.put("hits", mp.search(s.name, Json.str(b, "query"), String.valueOf(b.getOrDefault("kind", "mod")))
              .stream().map(ModpackCreator.Hit::json).toList());
          case "add" -> {
            List<ModpackCreator.Entry> added = mp.add(s.name, project, String.valueOf(b.getOrDefault("kind", "mod")));
            web.rec(req.user, "modpack add", s.name, added.stream().map(ModpackCreator.Entry::slug).toList().toString());
            out.put("added", added.stream().map(ModpackCreator.Entry::slug).toList());
          }
          case "remove" -> {
            List<String> gone = mp.remove(s.name, project);
            web.rec(req.user, "modpack remove", s.name, gone.toString());
            out.put("removed", gone);
          }
          case "side" -> mp.setSide(s.name, project, Json.str(b, "side"));
          case "meta" -> mp.setMeta(s.name, Json.str(b, "name"), Json.str(b, "loaderVersion"));
          case "update" -> out.put("changed", mp.updateAll(s.name));
          case "apply" -> {
            List<String> steps = new ArrayList<>();
            out.put("message", mp.apply(s.name, steps::add));
            out.put("steps", steps);
            web.rec(req.user, "modpack apply", s.name, String.valueOf(out.get("message")));
          }
          case "newlink" -> {
            out.put("link", mp.newToken(s.name));
            web.rec(req.user, "modpack newlink", s.name, null);
          }
          default -> {
            return WebResponse.error(400, "Unbekannte Aktion.");
          }
        }
        out.put("view", mp.view(s.name));
        return WebResponse.json(out);
      }
      default -> {
        return WebResponse.error(405, "Methode nicht erlaubt.");
      }
    }
  }
}
