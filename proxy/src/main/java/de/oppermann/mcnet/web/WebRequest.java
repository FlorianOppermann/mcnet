package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.Json;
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

public final class WebRequest {
  /** Größter JSON-Body, den das Dashboard annimmt. */
  static final int MAX_JSON = 1 << 20;

  public String method;
  public String path;
  public final Map<String, String> query = new LinkedHashMap<>();
  final Map<String, String> headers = new LinkedHashMap<>();
  InputStream body;
  long length = -1;
  String user;
  /** IP der Verbindung (öffentliche Karte: nicht aus Headern, die fälscht jeder). */
  public String remote;

  String header(String name) {
    return headers.get(name.toLowerCase(Locale.ROOT));
  }

  public String q(String k) {
    return query.get(k);
  }

  String cookie(String name) {
    String c = header("cookie");
    if (c == null) {
      return null;
    }
    for (String part : c.split(";")) {
      int eq = part.indexOf('=');
      if (eq > 0 && part.substring(0, eq).trim().equals(name)) {
        return part.substring(eq + 1).trim();
      }
    }
    return null;
  }

  String ip() {
    String f = header("x-forwarded-for");
    return f == null ? "direkt" : f.split(",")[0].trim();
  }

  Map<String, Object> json() throws IOException {
    if (length > MAX_JSON) {
      throw new UserException("Anfrage zu groß.");
    }
    byte[] b = body.readNBytes(MAX_JSON + 1);
    if (b.length > MAX_JSON) {
      throw new UserException("Anfrage zu groß.");
    }
    return b.length == 0 ? new LinkedHashMap<>() : Json.obj(Json.parse(new String(b, StandardCharsets.UTF_8)));
  }
}
