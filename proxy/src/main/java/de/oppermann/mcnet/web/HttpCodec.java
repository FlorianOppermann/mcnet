package de.oppermann.mcnet.web;

import de.oppermann.mcnet.util.Tar;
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

/** HTTP/1.1 lesen und schreiben (bewusst klein gehalten, kein Framework): Anfragen parsen, Antworten senden, Chunked-Uploads. */
final class HttpCodec {

  private HttpCodec() {
  }

  static WebRequest parse(InputStream in) throws IOException {
    String line = readLine(in);
    if (line == null || line.isEmpty()) {
      return null;
    }
    String[] parts = line.split(" ");
    if (parts.length < 3) {
      return null;
    }
    WebRequest r = new WebRequest();
    r.method = parts[0].toUpperCase(Locale.ROOT);
    String target = parts[1];
    int qm = target.indexOf('?');
    r.path = qm < 0 ? target : target.substring(0, qm);
    if (qm >= 0) {
      for (String kv : target.substring(qm + 1).split("&")) {
        if (kv.isEmpty()) {
          continue;
        }
        int eq = kv.indexOf('=');
        String k = URLDecoder.decode(eq < 0 ? kv : kv.substring(0, eq), StandardCharsets.UTF_8);
        String v = eq < 0 ? "" : URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8);
        r.query.put(k, v);
      }
    }
    for (int i = 0; i < 100; i++) {
      String h = readLine(in);
      if (h == null) {
        return null;
      }
      if (h.isEmpty()) {
        break;
      }
      int colon = h.indexOf(':');
      if (colon > 0) {
        r.headers.put(h.substring(0, colon).trim().toLowerCase(Locale.ROOT), h.substring(colon + 1).trim());
      }
    }
    String te = r.header("transfer-encoding");
    String cl = r.header("content-length");
    if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
      r.body = new ChunkedStream(in);
    } else if (cl != null) {
      r.length = Long.parseLong(cl.trim());
      r.body = new Tar.BoundedStream(in, r.length);
    } else {
      r.length = 0;
      r.body = InputStream.nullInputStream();
    }
    return r;
  }

  private static String readLine(InputStream in) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    int c;
    while ((c = in.read()) >= 0) {
      if (c == '\n') {
        break;
      }
      if (c != '\r') {
        b.write(c);
      }
      if (b.size() > 16384) {
        throw new IOException("Zeile zu lang");
      }
    }
    if (c < 0 && b.size() == 0) {
      return null;
    }
    return b.toString(StandardCharsets.ISO_8859_1);
  }

  static void write(OutputStream raw, WebResponse r) throws IOException {
    OutputStream out = new BufferedOutputStream(raw);
    StringBuilder h = new StringBuilder();
    h.append("HTTP/1.1 ").append(r.status).append(' ').append(reason(r.status)).append("\r\n");
    h.append("Content-Type: ").append(r.type).append("\r\n");
    h.append("Content-Length: ").append(r.body.length).append("\r\n");
    h.append("Connection: close\r\n");
    if (!r.headers.containsKey("Cache-Control")) {
      h.append("Cache-Control: no-store\r\n");
    }
    h.append("X-Content-Type-Options: nosniff\r\n");
    h.append("X-Frame-Options: DENY\r\n");
    h.append("Referrer-Policy: no-referrer\r\n");
    h.append("Content-Security-Policy: default-src 'self'; img-src 'self' data:; style-src 'self'; "
        + "script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'\r\n");
    for (Map.Entry<String, String> e : r.headers.entrySet()) {
      h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
    }
    h.append("\r\n");
    out.write(h.toString().getBytes(StandardCharsets.UTF_8));
    out.write(r.body);
    out.flush();
  }

  private static String reason(int s) {
    return switch (s) {
      case 200 -> "OK";
      case 400 -> "Bad Request";
      case 401 -> "Unauthorized";
      case 403 -> "Forbidden";
      case 404 -> "Not Found";
      case 302 -> "Found";
      case 405 -> "Method Not Allowed";
      case 413 -> "Payload Too Large";
      case 429 -> "Too Many Requests";
      case 503 -> "Service Unavailable";
      default -> "Error";
    };
  }

  /** Transfer-Encoding: chunked lesen. */
  static final class ChunkedStream extends InputStream {
    private final InputStream in;
    private long left;
    private boolean done;

    ChunkedStream(InputStream in) {
      this.in = in;
    }

    private boolean next() throws IOException {
      if (done) {
        return false;
      }
      if (left == 0) {
        String line = readLine(in);
        if (line == null) {
          done = true;
          return false;
        }
        if (line.isEmpty()) {
          line = readLine(in); // CRLF nach dem vorherigen Block
        }
        int semi = line.indexOf(';');
        left = Long.parseLong((semi < 0 ? line : line.substring(0, semi)).trim(), 16);
        if (left == 0) {
          while (true) { // Trailer
            String t = readLine(in);
            if (t == null || t.isEmpty()) {
              break;
            }
          }
          done = true;
          return false;
        }
      }
      return true;
    }

    @Override
    public int read() throws IOException {
      byte[] b = new byte[1];
      return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      if (!next()) {
        return -1;
      }
      int n = in.read(b, off, (int) Math.min(len, left));
      if (n < 0) {
        done = true;
        return -1;
      }
      left -= n;
      return n;
    }
  }
}
