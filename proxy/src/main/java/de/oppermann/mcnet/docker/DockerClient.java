package de.oppermann.mcnet.docker;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.Tar;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Sehr schlanker Client für die Docker Engine API. Spricht per HTTP mit dem
 * docker-socket-proxy (nicht direkt mit /var/run/docker.sock).
 */
public final class DockerClient {

  public static final class DockerException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    final int status;

    DockerException(int status, String message) {
      super(message);
      this.status = status;
    }
  }

  private final HttpClient http = HttpClient.newBuilder()
      .version(HttpClient.Version.HTTP_1_1)
      .connectTimeout(Duration.ofSeconds(5))
      .build();
  private final String base;

  public DockerClient(String baseUrl) {
    this.base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
  }

  // ---------------------------------------------------------------- low level

  private HttpResponse<byte[]> send(String method, String path, String jsonBody, Duration timeout) {
    HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout);
    if (jsonBody != null) {
      rb.header("Content-Type", "application/json");
      rb.method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
    } else {
      rb.method(method, HttpRequest.BodyPublishers.noBody());
    }
    try {
      return http.send(rb.build(), HttpResponse.BodyHandlers.ofByteArray());
    } catch (IOException e) {
      throw new DockerException(0, I18n.tr("dockerclient.docker_nicht_erreichbar", "base", base, "e", e));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new DockerException(0, "Docker-Aufruf unterbrochen");
    }
  }

  private String call(String method, String path, String body, Duration timeout, int... okCodes) {
    HttpResponse<byte[]> r = send(method, path, body, timeout);
    String text = new String(r.body(), StandardCharsets.UTF_8);
    for (int ok : okCodes) {
      if (r.statusCode() == ok) {
        return text;
      }
    }
    throw new DockerException(r.statusCode(), errorMessage(r.statusCode(), text));
  }

  static String errorMessage(int status, String text) {
    try {
      Object m = Json.obj(Json.parse(text)).get("message");
      if (m != null) {
        return "Docker " + status + ": " + m;
      }
    } catch (RuntimeException ignored) {
      // kein JSON
    }
    return "Docker " + status + ": " + text.strip();
  }

  private static String enc(String v) {
    return URLEncoder.encode(v, StandardCharsets.UTF_8);
  }

  // ---------------------------------------------------------------- API

  /** Alle Container (auch gestoppte) mit dem angegebenen Label, z. B. "mcnet.managed=true". */
  public List<Map<String, Object>> listByLabel(String label) {
    String filters = enc("{\"label\":[\"" + label + "\"]}");
    String text = call("GET", "/containers/json?all=true&filters=" + filters, null,
        Duration.ofSeconds(15), 200);
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object o : Json.arr(Json.parse(text))) {
      out.add(Json.obj(o));
    }
    return out;
  }

  /** Legt einen Container an; fehlt das Image, wird es erst gezogen. */
  public void create(String containerName, Map<String, Object> spec, String image) {
    String body = Json.write(spec);
    String path = "/containers/create?name=" + enc(containerName);
    HttpResponse<byte[]> r = send("POST", path, body, Duration.ofSeconds(60));
    if (r.statusCode() == 201) {
      return;
    }
    if (r.statusCode() == 404) { // "No such image"
      pull(image);
      call("POST", path, body, Duration.ofSeconds(60), 201);
      return;
    }
    throw new DockerException(r.statusCode(),
        errorMessage(r.statusCode(), new String(r.body(), StandardCharsets.UTF_8)));
  }

  void pull(String image) {
    String name = image;
    String tag = "latest";
    int colon = image.lastIndexOf(':');
    if (colon > image.lastIndexOf('/')) {
      name = image.substring(0, colon);
      tag = image.substring(colon + 1);
    }
    String text = call("POST", I18n.tr("dockerclient.images_create_fromimage_tag", "enc", enc(name), "enc2", enc(tag)), null,
        Duration.ofMinutes(15), 200);
    // Fehler beim Pull kommen trotz HTTP 200 als {"error": "..."} im Stream
    for (String line : text.split("\n")) {
      if (line.contains("\"error\"")) {
        throw new DockerException(500, I18n.tr("dockerclient.image_pull_fehlgeschlagen", "strip", line.strip()));
      }
    }
  }

  public void start(String container) {
    call("POST", "/containers/" + enc(container) + "/start", null, Duration.ofSeconds(60), 204, 304);
  }

  public void stop(String container, int timeoutSeconds) {
    call("POST", "/containers/" + enc(container) + "/stop?t=" + timeoutSeconds, null,
        Duration.ofSeconds(timeoutSeconds + 30L), 204, 304, 404);
  }

  public void remove(String container) {
    call("DELETE", "/containers/" + enc(container) + "?force=true", null,
        Duration.ofSeconds(60), 204, 404);
  }

  /** Container-Details oder null, wenn es ihn nicht gibt. */
  public Map<String, Object> inspect(String container) {
    HttpResponse<byte[]> r = send("GET", "/containers/" + enc(container) + "/json", null,
        Duration.ofSeconds(15));
    String text = new String(r.body(), StandardCharsets.UTF_8);
    if (r.statusCode() == 404) {
      return null;
    }
    if (r.statusCode() != 200) {
      throw new DockerException(r.statusCode(), errorMessage(r.statusCode(), text));
    }
    return Json.obj(Json.parse(text));
  }

  /** RAM (MB) und CPU (%) eines laufenden Containers; null bei Fehler. */
  public record Usage(int memMb, int limitMb, double cpuPercent) {
  }

  public Usage stats(String container) {
    HttpResponse<byte[]> r = send("GET", I18n.tr("dockerclient.containers_stats_stream_false", "enc", enc(container)),
        null, Duration.ofSeconds(15));
    if (r.statusCode() != 200) {
      return null;
    }
    return parseStats(Json.obj(Json.parse(new String(r.body(), StandardCharsets.UTF_8))));
  }

  public static Usage parseStats(Map<String, Object> s) {
    Map<String, Object> mem = Json.obj(s.get("memory_stats"));
    double usage = num(mem.get("usage"));
    Map<String, Object> ms = Json.obj(mem.get("stats"));
    // wie "docker stats": Seiten-Cache abziehen (cgroup v2: inactive_file, v1: total_inactive_file)
    double cache = ms.containsKey("inactive_file") ? num(ms.get("inactive_file"))
        : num(ms.get("total_inactive_file"));
    double limit = num(mem.get("limit"));
    Map<String, Object> cpu = Json.obj(s.get("cpu_stats"));
    Map<String, Object> pre = Json.obj(s.get("precpu_stats"));
    double cpuDelta = num(Json.obj(cpu.get("cpu_usage")).get("total_usage"))
        - num(Json.obj(pre.get("cpu_usage")).get("total_usage"));
    double sysDelta = num(cpu.get("system_cpu_usage")) - num(pre.get("system_cpu_usage"));
    double online = num(cpu.get("online_cpus"));
    if (online <= 0) {
      online = 1;
    }
    double pct = sysDelta > 0 && cpuDelta >= 0 ? cpuDelta / sysDelta * online * 100.0 : 0;
    return new Usage((int) (Math.max(0, usage - cache) / 1048576), (int) (limit / 1048576), pct);
  }

  private static double num(Object o) {
    return o instanceof Number n ? n.doubleValue() : 0;
  }

  // ---------------------------------------------------------------- Dateien & Hilfscontainer

  /** Ergebnis eines kurzlebigen Hilfscontainers. */
  public record JobResult(int exitCode, String output) {
  }

  /** Startet einen Wegwerf-Container, wartet auf das Ende und liefert Ausgabe + Exit-Code. */
  public JobResult runJob(String image, List<String> cmd, List<String> binds, int timeoutSeconds) {
    String name = "mcnet-job-" + Long.toHexString(System.nanoTime()) + Integer.toHexString(
        java.util.concurrent.ThreadLocalRandom.current().nextInt(0x10000));
    Map<String, Object> host = new java.util.LinkedHashMap<>();
    host.put("Binds", binds);
    host.put("NetworkMode", "none");
    Map<String, Object> spec = new java.util.LinkedHashMap<>();
    spec.put("Image", image);
    spec.put("Cmd", cmd);
    spec.put("Labels", Map.of("mcnet.job", "true"));
    spec.put("HostConfig", host);
    create(name, spec, image);
    try {
      start(name);
      String res = call("POST", "/containers/" + enc(name) + "/wait", null,
          Duration.ofSeconds(timeoutSeconds), 200);
      Object code = Json.obj(Json.parse(res)).get("StatusCode");
      String out = logs(name, 200);
      return new JobResult(code instanceof Number n ? n.intValue() : -1, out);
    } finally {
      remove(name);
    }
  }

  public boolean archiveExists(String container, String path) {
    HttpResponse<byte[]> r = send("HEAD", I18n.tr("dockerclient.containers_archive_path", "enc", enc(container), "enc2", enc(path)), null, Duration.ofSeconds(30));
    if (r.statusCode() == 200) {
      return true;
    }
    if (r.statusCode() == 404) {
      return false;
    }
    throw new DockerException(r.statusCode(), I18n.tr("dockerclient.docker_bei", "statusCode", r.statusCode(), "path", path));
  }

  /** Tar-Stream von path (Datei oder Ordner) oder null, wenn es ihn nicht gibt. */
  public java.io.InputStream archiveGet(String container, String path) throws IOException {
    HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/containers/" + enc(container)
        + "/archive?path=" + enc(path))).timeout(Duration.ofHours(2)).GET().build();
    HttpResponse<java.io.InputStream> r;
    try {
      r = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("unterbrochen");
    }
    if (r.statusCode() == 404) {
      r.body().close();
      return null;
    }
    if (r.statusCode() != 200) {
      String text;
      try (java.io.InputStream in = r.body()) {
        text = new String(in.readNBytes(4096), StandardCharsets.UTF_8);
      }
      throw new IOException(errorMessage(r.statusCode(), text));
    }
    return r.body();
  }

  public interface TarProducer {
    void write(Tar.Writer w) throws IOException;
  }

  /** Entpackt ein Tar (gestreamt) im Container unter path; Besitzer aus dem Tar (uid 1000). */
  public void archivePut(String container, String path, TarProducer producer) throws IOException {
    java.io.PipedInputStream in = new java.io.PipedInputStream(1 << 16);
    java.io.PipedOutputStream pout = new java.io.PipedOutputStream(in);
    IOException[] failed = new IOException[1];
    Thread writer = new Thread(() -> {
      try (Tar.Writer w = new Tar.Writer(pout)) {
        producer.write(w);
      } catch (IOException e) {
        failed[0] = e;
      } finally {
        try {
          pout.close();
        } catch (IOException ignored) {
          // schon zu
        }
      }
    }, "mcnet-tar");
    writer.setDaemon(true);
    writer.start();
    HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/containers/" + enc(container)
            + "/archive?copyUIDGID=true&path=" + enc(path)))
        .timeout(Duration.ofHours(2))
        .header("Content-Type", "application/x-tar")
        .PUT(HttpRequest.BodyPublishers.ofInputStream(() -> in)).build();
    HttpResponse<byte[]> r;
    try {
      r = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
      writer.join(60_000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("unterbrochen");
    } finally {
      in.close();
    }
    if (failed[0] != null) {
      throw failed[0];
    }
    if (r.statusCode() != 200) {
      throw new IOException(errorMessage(r.statusCode(), new String(r.body(), StandardCharsets.UTF_8)));
    }
  }

  /** Erreichbarkeit prüfen (GET /_ping). */
  public boolean ping() {
    try {
      HttpResponse<byte[]> r = send("GET", "/_ping", null, Duration.ofSeconds(4));
      return r.statusCode() == 200;
    } catch (DockerException e) {
      return false;
    }
  }

  /** Arbeitsspeicher des Docker-Hosts (MB) laut /info. */
  int hostMemoryMb() {
    Object m = Json.obj(Json.parse(call("GET", "/info", null, Duration.ofSeconds(10), 200))).get("MemTotal");
    return m instanceof Number n ? (int) (n.longValue() / 1048576) : 0;
  }

  public String logs(String container, int tail) {
    HttpResponse<byte[]> r = send("GET", I18n.tr("dockerclient.containers_logs_stdout_true_stderr", "enc", enc(container), "tail", tail), null, Duration.ofSeconds(15));
    if (r.statusCode() != 200) {
      throw new DockerException(r.statusCode(),
          errorMessage(r.statusCode(), new String(r.body(), StandardCharsets.UTF_8)));
    }
    return demux(r.body());
  }

  /** Docker liefert Logs ohne TTY in Frames: [stream,0,0,0,len(4 Byte BE)] + Nutzdaten. */
  static String demux(byte[] b) {
    if (b.length < 8 || (b[0] != 1 && b[0] != 2) || b[1] != 0 || b[2] != 0 || b[3] != 0) {
      return new String(b, StandardCharsets.UTF_8);
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int p = 0;
    while (p + 8 <= b.length) {
      int len = ((b[p + 4] & 0xff) << 24) | ((b[p + 5] & 0xff) << 16)
          | ((b[p + 6] & 0xff) << 8) | (b[p + 7] & 0xff);
      p += 8;
      int n = Math.min(len, b.length - p);
      out.write(b, p, n);
      p += n;
    }
    return out.toString(StandardCharsets.UTF_8);
  }
}
