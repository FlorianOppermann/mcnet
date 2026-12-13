package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.Msg;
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

/** Befehle aus dem Dashboard ausführen und ihre Antworten als Feed zurückgeben. */
final class CommandApi {

  private final Web web;

  CommandApi(Web web) {
    this.web = web;
  }

  private WebCommandSource source(String user) {
    return new WebCommandSource(user, msg -> push(user, msg));
  }

  private void push(String user, String msg) {
    Deque<Object[]> d = web.feeds.computeIfAbsent(WebAccounts.key(user), k -> new ArrayDeque<>());
    synchronized (d) {
      d.addLast(new Object[] {web.seq.incrementAndGet(), msg});
      while (d.size() > 200) {
        d.removeFirst();
      }
    }
  }

  WebResponse action(WebRequest req) throws IOException {
    Map<String, Object> b = req.json();
    String action = Json.str(b, "action");
    if (action == null) {
      throw new UserException("action fehlt");
    }
    WebCommandSource src = source(req.user);
    long before = web.seq.get();
    Object data = web.bridge.handle(src, action, b);
    if (data instanceof CompletableFuture<?> f) {
      try {
        data = f.get(60, TimeUnit.SECONDS);
      } catch (java.util.concurrent.ExecutionException e) {
        throw Msg.isExpected(e) ? (UserException) Msg.unwrap(e) : new UserException("Fehler: " + Msg.unwrap(e).getMessage());
      } catch (java.util.concurrent.TimeoutException e) {
        throw new UserException("Zeitüberschreitung");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new UserException("Abgebrochen");
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("seq", before);
    return WebResponse.json(out);
  }

  WebResponse feed(WebRequest req) {
    long after = 0;
    try {
      after = Long.parseLong(req.q("after") == null ? "0" : req.q("after"));
    } catch (NumberFormatException ignored) {
      // 0
    }
    List<Object> out = new ArrayList<>();
    Deque<Object[]> d = web.feeds.get(WebAccounts.key(req.user));
    long last = web.seq.get();
    if (d != null) {
      synchronized (d) {
        for (Object[] m : d) {
          if ((long) m[0] > after) {
            out.add(Map.of("seq", m[0], "text", m[1]));
          }
        }
      }
    }
    return WebResponse.json(Map.of("messages", out, "seq", last));
  }
}
