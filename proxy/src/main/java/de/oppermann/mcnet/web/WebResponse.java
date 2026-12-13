package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.Json;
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

public final class WebResponse {
  public int status = 200;
  public String type = "application/json; charset=utf-8";
  public byte[] body = new byte[0];
  public final Map<String, String> headers = new LinkedHashMap<>();

  public static WebResponse json(Object o) {
    WebResponse r = new WebResponse();
    r.body = Json.write(o).getBytes(StandardCharsets.UTF_8);
    return r;
  }

  public static WebResponse error(int status, String msg) {
    WebResponse r = json(Map.of("error", msg));
    r.status = status;
    return r;
  }
}
