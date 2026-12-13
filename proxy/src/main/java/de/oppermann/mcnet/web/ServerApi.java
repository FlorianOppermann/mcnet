package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.node.ServerFiles;
import de.oppermann.mcnet.server.JarInstaller;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.util.Tar;
import de.oppermann.mcnet.util.UserException;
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

/** Dashboard-API rund um einen Server: Logs, Konsole, Dateien, Welt- und Jar-Uploads. */
final class ServerApi {

  private final Web web;

  ServerApi(Web web) {
    this.web = web;
  }

  ManagedServer server(WebRequest req) {
    ManagedServer s = web.mgr.get(req.q("server"));
    if (s == null) {
      throw new UserException("Server gibt es nicht.");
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
      throw new UserException("Befehl fehlt.");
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
          return WebResponse.error(404, "Datei nicht gefunden.");
        }
        WebResponse r = new WebResponse();
        if (download) {
          if (b.length > Web.MAX_DOWNLOAD) {
            return WebResponse.error(413, "Zu groß für den Browser-Download (max. 64 MB) – bitte per scp holen.");
          }
          String fn = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
          r.type = "application/octet-stream";
          r.headers.put("Content-Disposition", "attachment; filename=\"" + fn.replace("\"", "") + "\"");
          r.body = b;
          return r;
        }
        if (b.length > Web.MAX_TEXT) {
          return WebResponse.error(413, "Zu groß für den Editor – bitte herunterladen.");
        }
        return WebResponse.json(Map.of("text", new String(b, StandardCharsets.UTF_8)));
      }
      case "PUT" -> {
        if (req.length > Web.MAX_UPLOAD) {
          return WebResponse.error(413, "Datei zu groß (max. 4 GB).");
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
            return WebResponse.error(413, "Datei zu groß (max. 4 GB).");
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
        return WebResponse.error(400, "Methode nicht erlaubt.");
      }
    }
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
        return WebResponse.error(413, "Welt zu groß (max. 4 GB).");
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
      return WebResponse.error(413, "Jar zu groß (max. 512 MB).");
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
    out.put("kindLabel", info.kind().label);
    out.put("software", info.software());
    out.put("version", info.version());
    out.put("size", size);
    return WebResponse.json(out);
  }
}
