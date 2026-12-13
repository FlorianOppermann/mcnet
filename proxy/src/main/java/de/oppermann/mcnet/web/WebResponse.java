package de.oppermann.mcnet.web;

import de.oppermann.mcnet.common.Json;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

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
