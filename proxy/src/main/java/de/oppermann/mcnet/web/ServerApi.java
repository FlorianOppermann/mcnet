package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.util.Tar;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Dashboard-API rund um einen Server: Logs, Konsole, Dateien, Welt- und Jar-Uploads. */
final class ServerApi {

  private final Web web;

  ServerApi(Web web) {
    this.web = web;
  }

  ManagedServer server(WebRequest req) {
    ManagedServer s = web.mgr.get(req.q("server"));
    if (s == null) {
      throw new UserException(I18n.tr("serverapi.server_gibt_es_nicht"));
    }
    return s;
  }

  WebResponse logs(WebRequest req) {
    ManagedServer s = server(req);
    int lines = 300;
    try {
      lines = Math.max(10, Math.min(2000, Integer.parseInt(req.q("lines"))));
    } catch (RuntimeException ignored) {
      // Standard
    }
    String text = web.mgr.access().logsAsync(s, lines).join();
    return WebResponse.json(Map.of("text", text));
  }

  WebResponse console(WebRequest req) throws IOException {
    Map<String, Object> b = req.json();
    String server = Json.str(b, "server");
    String cmd = Json.str(b, "command");
    if (cmd == null || cmd.isBlank() || cmd.length() > 1000) {
      throw new UserException(I18n.tr("serverapi.befehl_fehlt"));
    }
    cmd = cmd.strip();
    if (cmd.startsWith("/")) {
      cmd = cmd.substring(1);
    }
    web.log.info("Dashboard-Konsole " + req.user + " @ " + server + ": " + cmd);
    web.rec(req.user, "console", server, cmd);
    String out = web.mgr.access().console(server, cmd).join();
    return WebResponse.json(Map.of("output", out == null ? "" : out));
  }

  WebResponse files(WebRequest req) throws IOException {
    ManagedServer s = server(req);
    List<Object> out = new ArrayList<>();
    for (ServerFiles.FileInfo f : web.mgr.access().listFiles(s.name, req.q("path"))) {
      out.add(Map.of("name", f.name(), "dir", f.dir(), "size", f.size()));
    }
    return WebResponse.json(Map.of("files", out, "running", s.running, "node", s.node));
  }

  WebResponse file(WebRequest req) throws IOException {
    ManagedServer s = server(req);
    String path = req.q("path");
    switch (req.method) {
      case "GET" -> {
        boolean download = "1".equals(req.q("download"));
        int max = download ? Web.MAX_DOWNLOAD : Web.MAX_TEXT;
        byte[] b = web.mgr.access().readFile(s.name, path, max + 1);
        if (b == null) {
          return WebResponse.error(404, I18n.tr("serverapi.datei_nicht_gefunden"));
        }
        WebResponse r = new WebResponse();
        if (download) {
          if (b.length > Web.MAX_DOWNLOAD) {
            return WebResponse.error(413, I18n.tr("serverapi.zu_gross_fuer_den_browser"));
          }
          String fn = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
          r.type = "application/octet-stream";
          r.headers.put("Content-Disposition", "attachment; filename=\"" + fn.replace("\"", "") + "\"");
          r.body = b;
          return r;
        }
        if (b.length > Web.MAX_TEXT) {
          return WebResponse.error(413, I18n.tr("serverapi.zu_gross_fuer_den_editor"));
        }
        return WebResponse.json(Map.of("text", new String(b, StandardCharsets.UTF_8)));
      }
      case "PUT" -> {
        if (req.length > Web.MAX_UPLOAD) {
          return WebResponse.error(413, I18n.tr("serverapi.datei_zu_gross_max_4"));
        }
        InputStream body = req.body;
        long size = req.length;
        Path tmp = null;
        if (size < 0) { // chunked → erst zwischenspeichern, damit die Größe feststeht
          tmp = Files.createTempFile("mcnet-upload-", ".bin");
          try (OutputStream o = Files.newOutputStream(tmp)) {
            size = new Tar.BoundedStream(body, Web.MAX_UPLOAD + 1).transferTo(o);
          }
          if (size > Web.MAX_UPLOAD) {
            Files.deleteIfExists(tmp);
            return WebResponse.error(413, I18n.tr("serverapi.datei_zu_gross_max_4"));
          }
          body = Files.newInputStream(tmp);
        }
        try {
          web.mgr.access().writeFile(s.name, path, body, size);
        } finally {
          body.close();
          if (tmp != null) {
            Files.deleteIfExists(tmp);
          }
        }
        web.log.info("Dashboard: " + req.user + " hat " + s.name + "/" + path + " gespeichert (" + size + " Bytes)");
        web.rec(req.user, "file save", s.name, path);
        return WebResponse.json(Map.of("ok", true, "size", size));
      }
      case "DELETE" -> {
        web.mgr.access().deleteFile(s.name, path);
        web.log.info("Dashboard: " + req.user + " hat " + s.name + "/" + path + " gelöscht");
        web.rec(req.user, "file delete", s.name, path);
        return WebResponse.json(Map.of("ok", true));
      }
      default -> {
        return WebResponse.error(400, I18n.tr("serverapi.methode_nicht_erlaubt"));
      }
    }
  }

  /**
   * Spielregeln eines laufenden Servers: GET liefert Schwierigkeit und Regeln, POST setzt eins davon
   * ({@code {rule, value}}, {@code {difficulty}}, {@code {time}} oder {@code {weather}}).
   */
  WebResponse rules(WebRequest req) throws IOException {
    ManagedServer s = server(req);
    var gr = web.mgr.gameRules();
    if (req.method.equals("GET")) {
      if (!s.running) {
        return WebResponse.json(Map.of("running", false));
      }
      Map<String, Object> m = new LinkedHashMap<>(gr.read(s));
      m.put("running", true);
      return WebResponse.json(m);
    }
    if (!req.method.equals("POST")) {
      return WebResponse.error(405, I18n.tr("serverapi.methode_nicht_erlaubt"));
    }
    Map<String, Object> b = req.json();
    String detail;
    if (b.get("rule") != null) {
      String v = gr.set(s, Json.str(b, "rule"), String.valueOf(b.get("value")));
      detail = Json.str(b, "rule") + "=" + v;
    } else if (b.get("difficulty") != null) {
      gr.difficulty(s, Json.str(b, "difficulty"));
      detail = "difficulty=" + Json.str(b, "difficulty");
    } else if (b.get("time") != null) {
      gr.time(s, Json.str(b, "time"));
      detail = "time=" + Json.str(b, "time");
    } else if (b.get("weather") != null) {
      gr.weather(s, Json.str(b, "weather"));
      detail = "weather=" + Json.str(b, "weather");
    } else {
      return WebResponse.error(400, I18n.tr("serverapi.methode_nicht_erlaubt"));
    }
    web.rec(req.user, "gamerule", s.name, detail);
    return WebResponse.json(Map.of("ok", true));
  }

  WebResponse world(WebRequest req) throws IOException {
    if (!req.method.equals("PUT")) {
      return WebResponse.error(400, "PUT erwartet.");
    }
    ManagedServer s = server(req);
    Path zip = Files.createTempFile("mcnet-world-", ".zip");
    try {
      long n;
      try (OutputStream o = Files.newOutputStream(zip)) {
        n = new Tar.BoundedStream(req.body, Web.MAX_UPLOAD + 1).transferTo(o);
      }
      if (n > Web.MAX_UPLOAD) {
        return WebResponse.error(413, I18n.tr("serverapi.welt_zu_gross_max_4"));
      }
      web.mgr.worlds().installWorldZip(s.name, zip).join();
      web.log.info("Dashboard: " + req.user + " hat eine Welt in " + s.name + " hochgeladen (" + n + " Bytes)");
      web.rec(req.user, "world upload", s.name, (n / 1_048_576) + " MB");
      return WebResponse.json(Map.of("ok", true));
    } finally {
      Files.deleteIfExists(zip);
    }
  }

  /** Eigene Server-Jar hochladen: liegt dann 24 h bereit für /mc create … custom jar=upload:&lt;id&gt;. */
  WebResponse jarUpload(WebRequest req) throws IOException {
    if (!req.method.equals("PUT")) {
      return WebResponse.error(400, "PUT erwartet.");
    }
    if (req.length > JarInstaller.MAX_BYTES) {
      return WebResponse.error(413, I18n.tr("serverapi.jar_zu_gross_max_512"));
    }
    String id = JarInstaller.stage(web.mgr.jarStage(), req.body, JarInstaller.MAX_BYTES);
    Path f = web.mgr.jarStage().resolve(id + ".jar");
    JarInstaller.Info info;
    try {
      info = JarInstaller.inspect(f);
    } catch (IOException | RuntimeException e) {
      Files.deleteIfExists(f);
      throw e;
    }
    long size = Files.size(f);
    web.log.info("Dashboard: " + req.user + " hat eine Server-Jar hochgeladen (" + info.software() + ", " + size + " Bytes)");
    web.rec(req.user, "jar upload", null, info.software() + (info.version() != null ? " " + info.version() : ""));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("jar", "upload:" + id);
    out.put("kind", info.kind().id);
    out.put("kindLabel", info.kind().label());
    out.put("software", info.software());
    out.put("version", info.version());
    out.put("size", size);
    return WebResponse.json(out);
  }
}
