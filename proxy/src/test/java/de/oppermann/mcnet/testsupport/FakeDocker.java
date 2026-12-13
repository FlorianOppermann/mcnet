package de.oppermann.mcnet.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** Nachgebaute Docker-API (eine Instanz = ein Rechner). Dateien über echtes tar, Jobs über echtes sh. */
public final class FakeDocker {
  final Path backing;               // entspricht /servers auf diesem Rechner
  public final Map<String, Map<String, Object>> containers = new ConcurrentHashMap<>();
  final Map<String, String> jobOut = new ConcurrentHashMap<>();
  final Map<String, Integer> jobCode = new ConcurrentHashMap<>();
  public volatile boolean down;
  public final HttpServer hs;

  public FakeDocker(Path backing) throws IOException {
    this.backing = backing;
    hs = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    hs.setExecutor(Executors.newCachedThreadPool());
    hs.createContext("/", this::handle);
    hs.start();
  }

  public String url() {
    return "http://127.0.0.1:" + hs.getAddress().getPort();
  }

  static void reply(HttpExchange ex, int code, byte[] body) throws IOException {
    if (ex.getRequestMethod().equals("HEAD")) {
      ex.sendResponseHeaders(code, -1);
      ex.close();
      return;
    }
    ex.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
    if (body.length > 0) {
      try (OutputStream o = ex.getResponseBody()) {
        o.write(body);
      }
    }
    ex.close();
  }

  static String q(HttpExchange ex, String k) {
    String query = ex.getRequestURI().getRawQuery();
    if (query == null) {
      return null;
    }
    for (String kv : query.split("&")) {
      int e = kv.indexOf('=');
      if (e > 0 && kv.substring(0, e).equals(k)) {
        return java.net.URLDecoder.decode(kv.substring(e + 1), StandardCharsets.UTF_8);
      }
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private void handle(HttpExchange ex) throws IOException {
    try {
      if (down) {
        reply(ex, 503, "{\"message\":\"down\"}".getBytes());
        return;
      }
      String m = ex.getRequestMethod();
      String path = ex.getRequestURI().getPath();
      if (path.equals("/_ping")) {
        reply(ex, 200, "OK".getBytes());
        return;
      }
      if (path.equals("/containers/json")) {
        List<Object> l = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : containers.entrySet()) {
          if (e.getValue().get("Labels") instanceof Map<?, ?> lab && "true".equals(lab.get("mcnet.managed"))) {
            l.add(Map.of("Names", List.of("/" + e.getKey()), "Labels", lab, "State",
                Boolean.TRUE.equals(e.getValue().get("_running")) ? "running" : "exited", "Status", "x"));
          }
        }
        reply(ex, 200, Json.write(l).getBytes());
        return;
      }
      if (path.equals("/containers/create")) {
        Map<String, Object> spec = Json.obj(Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        containers.put(q(ex, "name"), new LinkedHashMap<>(spec));
        reply(ex, 201, "{\"Id\":\"x\"}".getBytes());
        return;
      }
      String[] p = path.split("/");
      if (p.length >= 3 && p[1].equals("containers")) {
        String name = p[2];
        Map<String, Object> c = containers.get(name);
        String op = p.length > 3 ? p[3] : "";
        if (c == null) {
          reply(ex, 404, "{\"message\":\"No such container\"}".getBytes());
          return;
        }
        switch (op) {
          case "json" -> reply(ex, 200, Json.write(Map.of("State", Map.of("Running", Boolean.TRUE.equals(c.get("_running")),
              "OOMKilled", false, "ExitCode", 0), "Config", Map.of("Image", c.get("Image")))).getBytes());
          case "start" -> {
            if (name.startsWith("mcnet-job-")) {
              runJob(name, c);
            } else {
              c.put("_running", true);
            }
            reply(ex, 204, new byte[0]);
          }
          case "stop" -> {
            c.put("_running", false);
            reply(ex, 204, new byte[0]);
          }
          case "wait" -> reply(ex, 200, ("{\"StatusCode\":" + jobCode.getOrDefault(name, 0) + "}").getBytes());
          case "logs" -> reply(ex, 200, jobOut.getOrDefault(name, "").getBytes());
          case "stats" -> reply(ex, 200, "{}".getBytes());
          case "archive" -> archive(ex, m, q(ex, "path"));
          case "" -> {
            if (m.equals("DELETE")) {
              containers.remove(name);
              reply(ex, 204, new byte[0]);
            } else {
              reply(ex, 404, new byte[0]);
            }
          }
          default -> reply(ex, 404, new byte[0]);
        }
        return;
      }
      reply(ex, 404, "{\"message\":\"?\"}".getBytes());
    } catch (Exception e) {
      reply(ex, 500, ("{\"message\":\"" + e.toString().replace("\"", "'") + "\"}").getBytes());
    }
  }

  @SuppressWarnings("unchecked")
  private void runJob(String name, Map<String, Object> c) throws Exception {
    List<String> cmd = new ArrayList<>((List<String>) (List<?>) c.get("Cmd"));
    String script = cmd.get(2).replace("/servers", backing.toString());
    script = script.replaceAll("chown -R 1000:1000 \"[^\"]*\"", "true");
    cmd.set(2, script);
    Process pr = new ProcessBuilder(cmd).redirectErrorStream(true).start();
    String out = new String(pr.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    jobCode.put(name, pr.waitFor());
    jobOut.put(name, out);
  }

  private void archive(HttpExchange ex, String method, String path) throws Exception {
    Path target = backing.resolve(path.replaceFirst("^/servers/?", ""));
    switch (method) {
      case "HEAD" -> reply(ex, Files.exists(target) ? 200 : 404, new byte[0]);
      case "GET" -> {
        if (!Files.exists(target)) {
          reply(ex, 404, "{\"message\":\"not found\"}".getBytes());
          return;
        }
        Process pr = new ProcessBuilder("tar", "-c", "-C", target.getParent().toString(),
            target.getFileName().toString()).start();
        byte[] b = pr.getInputStream().readAllBytes();
        pr.waitFor();
        reply(ex, 200, b);
      }
      case "PUT" -> {
        Files.createDirectories(target);
        Process pr = new ProcessBuilder("tar", "-x", "-C", target.toString()).redirectErrorStream(true).start();
        try (OutputStream o = pr.getOutputStream()) {
          ex.getRequestBody().transferTo(o);
        }
        String out = new String(pr.getInputStream().readAllBytes());
        int code = pr.waitFor();
        reply(ex, code == 0 ? 200 : 400, code == 0 ? new byte[0]
            : ("{\"message\":\"tar: " + out.replace("\"", "'").replace("\n", " ") + "\"}").getBytes());
      }
      default -> reply(ex, 405, new byte[0]);
    }
  }
}
