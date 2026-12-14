package de.oppermann.mcnet.server;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Neueste Versionen von Paper, Purpur, Minecraft und Modpacks (Modrinth / CurseForge). */
public final class UpdateChecker {

  /** Bekanntes Update für einen Server. kind: "version" oder "pack". */
  public record Update(String kind, String from, String to, String toId) {
  }

  /** Eine Modpack-Version: id zum Festhalten, label zum Anzeigen. */
  public record PackVersion(String id, String label) {
  }

  static final Pattern RELEASE = Pattern.compile("[0-9]+(\\.[0-9]+)+");
  private static final Pattern MODRINTH_URL = Pattern.compile("https://modrinth\\.com/modpack/([A-Za-z0-9_\\-]+)");
  private static final Pattern CURSEFORGE_URL =
      Pattern.compile("https://(?:www\\.)?curseforge\\.com/minecraft/modpacks/([A-Za-z0-9_\\-]+)");

  private static final Pattern TPS_PAPER = Pattern.compile("TPS from last[^:]*:\\s*\\*?([0-9]+(?:\\.[0-9]+)?)");

  private static final Pattern TPS_FORGE = Pattern.compile("Mean TPS:\\s*([0-9]+(?:\\.[0-9]+)?)");

  private static final Pattern TPS_NEO = Pattern.compile("Overall\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)\\s*TPS");

  private UpdateChecker() {
  }

  static String get(String url, Map<String, String> headers) throws IOException, InterruptedException {
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
        .header("User-Agent", ModpackInstaller.UA).header("Accept", "application/json");
    headers.forEach(b::header);
    HttpResponse<String> r = ModpackInstaller.HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    if (r.statusCode() != 200) {
      throw new IOException(I18n.tr("updatechecker.http_von", "statusCode", r.statusCode(), "host", URI.create(url).getHost()));
    }
    return r.body();
  }

  /** Vergleicht Release-Versionen numerisch ("26.3" &gt; "1.21.4"). */
  public static int compare(String a, String b) {
    String[] x = a.split("\\.");
    String[] y = b.split("\\.");
    for (int i = 0; i < Math.max(x.length, y.length); i++) {
      int p = i < x.length ? parseInt(x[i]) : 0;
      int q = i < y.length ? parseInt(y[i]) : 0;
      if (p != q) {
        return Integer.compare(p, q);
      }
    }
    return 0;
  }

  private static int parseInt(String s) {
    try {
      return Integer.parseInt(s);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  static String newest(List<String> versions) {
    String best = null;
    for (String v : versions) {
      if (v != null && RELEASE.matcher(v).matches() && (best == null || compare(v, best) > 0)) {
        best = v;
      }
    }
    return best;
  }

  // ---------------------------------------------------------------- Server-Software

  /** Paper (Fill v3): {"versions": {"26.3": ["26.3", …], …}}. */
  public static String latestPaper(String body) {
    List<String> all = new ArrayList<>();
    for (Object group : Json.obj(Json.obj(Json.parse(body)).get("versions")).values()) {
      for (Object v : Json.arr(group)) {
        all.add(String.valueOf(v));
      }
    }
    return newest(all);
  }

  /** Purpur: {"versions": ["1.21.4", …]}. */
  public static String latestPurpur(String body) {
    List<String> all = new ArrayList<>();
    for (Object v : Json.arr(Json.obj(Json.parse(body)).get("versions"))) {
      all.add(String.valueOf(v));
    }
    return newest(all);
  }

  /** Mojang: {"latest": {"release": "26.3"}}. */
  public static String latestRelease(String body) {
    return Json.str(Json.obj(Json.obj(Json.parse(body)).get("latest")), "release");
  }

  static String fetchLatest(ServerType type) throws IOException, InterruptedException {
    return switch (type) {
      case PAPER -> latestPaper(get("https://fill.papermc.io/v3/projects/paper", Map.of()));
      case PURPUR -> latestPurpur(get("https://api.purpurmc.org/v2/purpur", Map.of()));
      case FABRIC -> latestRelease(get("https://piston-meta.mojang.com/mc/game/version_manifest_v2.json", Map.of()));
      default -> null;
    };
  }

  // ---------------------------------------------------------------- Modpacks

  public static String slug(ModpackInstaller.Source src) {
    if (!src.url()) {
      return src.value();
    }
    Matcher m = (src.platform() == ModpackInstaller.Platform.MODRINTH ? MODRINTH_URL : CURSEFORGE_URL).matcher(src.value());
    return m.find() ? m.group(1) : null;
  }

  /** Modrinth: neueste Version (Liste ist nach Datum absteigend). */
  public static PackVersion latestModrinth(String body) {
    List<Object> list = Json.arr(Json.parse(body));
    for (Object o : list) {
      Map<String, Object> v = Json.obj(o);
      if (!"release".equals(Json.str(v, "version_type")) && list.size() > 1) {
        continue;
      }
      return new PackVersion(Json.str(v, "id"), Json.str(v, "version_number"));
    }
    return null;
  }

  /** CurseForge: Hauptdatei des Packs laut Suche. */
  public static PackVersion latestCurseForge(String body) {
    List<Object> data = Json.arr(Json.obj(Json.parse(body)).get("data"));
    if (data.isEmpty()) {
      return null;
    }
    Map<String, Object> mod = Json.obj(data.get(0));
    Object mainId = mod.get("mainFileId");
    if (!(mainId instanceof Number n)) {
      return null;
    }
    String label = "Datei " + n.longValue();
    for (Object f : Json.arr(mod.get("latestFiles"))) {
      Map<String, Object> file = Json.obj(f);
      if (file.get("id") instanceof Number id && id.longValue() == n.longValue()) {
        String dn = Json.str(file, "displayName");
        if (dn != null) {
          label = dn;
        }
      }
    }
    return new PackVersion(Long.toString(n.longValue()), label);
  }

  /** Neueste Version eines Packs oder null (CurseForge nur mit eigenem API-Key). */
  static PackVersion fetchPack(ModpackInstaller.Source src, String cfKey) throws IOException, InterruptedException {
    String slug = slug(src);
    if (slug == null) {
      return null;
    }
    if (src.platform() == ModpackInstaller.Platform.MODRINTH) {
      return latestModrinth(get("https://api.modrinth.com/v2/project/" + URLEncoder.encode(slug, StandardCharsets.UTF_8)
          + "/version", Map.of()));
    }
    if (cfKey == null || cfKey.isBlank()) {
      return null;
    }
    return latestCurseForge(get("https://api.curseforge.com/v1/mods/search?gameId=432&classId=4471&slug="
        + URLEncoder.encode(slug, StandardCharsets.UTF_8), Map.of("x-api-key", cfKey)));
  }

  // ---------------------------------------------------------------- TPS

  /** TPS aus der Antwort von "tps" (Paper), "forge tps" oder "neoforge tps". */
  public static Double parseTps(String out) {
    if (out == null) {
      return null;
    }
    String s = out.replaceAll("§.", "");
    for (Pattern p : List.of(TPS_PAPER, TPS_FORGE, TPS_NEO)) {
      Matcher m = p.matcher(s);
      if (m.find()) {
        return Math.min(20.0, Double.parseDouble(m.group(1)));
      }
    }
    return null;
  }

  /** Befehl, der die TPS liefert, oder null (z. B. reines Fabric). */
  public static String tpsCommand(ManagedServer s) {
    if (s.paperLike()) {
      return "tps";
    }
    String loader = s.type == ServerType.MODPACK ? s.loader : s.type.isModded() ? s.type.id() : null;
    if ("neoforge".equals(loader)) {
      return "neoforge tps";
    }
    if ("forge".equals(loader)) {
      return "forge tps";
    }
    return null;
  }
}
