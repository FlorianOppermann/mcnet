package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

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
      throw new UserException(I18n.tr("webrequest.anfrage_zu_gross"));
    }
    byte[] b = body.readNBytes(MAX_JSON + 1);
    if (b.length > MAX_JSON) {
      throw new UserException(I18n.tr("webrequest.anfrage_zu_gross"));
    }
    return b.length == 0 ? new LinkedHashMap<>() : Json.obj(Json.parse(new String(b, StandardCharsets.UTF_8)));
  }
}
