package de.oppermann.mcnet.node;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Startet/stoppt den Container eines Knotens über die Proxmox-API (API-Token).
 * Proxmox nutzt meist ein selbstsigniertes Zertifikat: wir vertrauen genau dem Zertifikat
 * mit dem eingetragenen SHA-256-Fingerabdruck – nichts sonst.
 */
public final class ProxmoxClient {

  private final String base;      // https://192.168.1.10:8006
  private final String token;     // root@pam!mcnet=uuid
  private final String pveNode;   // pve
  private final int vmid;         // 113
  private final String type;      // lxc oder qemu
  private final SSLContext ssl;

  public ProxmoxClient(String base, String token, String pveNode, int vmid, String type, String fingerprint) {
    this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    this.token = token;
    this.pveNode = pveNode;
    this.vmid = vmid;
    this.type = type;
    this.ssl = pinned(normalize(fingerprint));
  }

  static String normalize(String fp) {
    String hex = fp == null ? "" : fp.replace(":", "").replace(" ", "").toLowerCase(Locale.ROOT);
    if (!hex.matches("[0-9a-f]{64}")) {
      throw new UserException(I18n.tr("proxmoxclient.proxmox_fingerprint_muss_sha_256"));
    }
    return hex;
  }

  private static SSLContext pinned(String expectedHex) {
    TrustManager tm = new X509TrustManager() {
      @Override
      public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        throw new CertificateException(I18n.tr("proxmoxclient.nicht_unterstuetzt"));
      }

      @Override
      public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        if (chain == null || chain.length == 0) {
          throw new CertificateException(I18n.tr("proxmoxclient.kein_zertifikat"));
        }
        try {
          String got = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
          if (!got.equals(expectedHex)) {
            throw new CertificateException(I18n.tr("proxmoxclient.fingerabdruck_passt_nicht_proxmox_zertifikat"));
          }
        } catch (java.security.NoSuchAlgorithmException e) {
          throw new CertificateException(e);
        }
      }

      @Override
      public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
      }
    };
    try {
      SSLContext ctx = SSLContext.getInstance("TLS");
      ctx.init(null, new TrustManager[] {tm}, null);
      return ctx;
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private Map<String, Object> call(String method, String path) throws IOException {
    HttpURLConnection c = (HttpURLConnection) URI.create(base + "/api2/json" + path).toURL().openConnection();
    if (c instanceof HttpsURLConnection https) {
      https.setSSLSocketFactory(ssl.getSocketFactory());
      // Zertifikat ist über den Fingerabdruck fest gepinnt – der Name (IP vs. "pve") spielt keine Rolle
      https.setHostnameVerifier((h, s) -> true);
    } else {
      throw new IOException(I18n.tr("proxmoxclient.proxmox_adresse_muss_mit_https"));
    }
    c.setRequestMethod(method);
    c.setConnectTimeout(8000);
    c.setReadTimeout(20000);
    c.setRequestProperty("Authorization", "PVEAPIToken=" + token);
    if (method.equals("POST")) {
      c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
      try (OutputStream o = c.getOutputStream()) {
        o.write(new byte[0]);
      }
    }
    int code = c.getResponseCode();
    String body;
    try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
      body = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    if (code == 401) {
      throw new IOException(I18n.tr("proxmoxclient.proxmox_lehnt_api_token_ab"));
    }
    if (code == 403) {
      throw new IOException(I18n.tr("proxmoxclient.dem_api_token_fehlt_berechtigung", "vmid", vmid));
    }
    if (code >= 300) {
      throw new IOException("Proxmox " + code + ": " + body.strip());
    }
    return body.isBlank() ? Map.of() : Json.obj(Json.parse(body));
  }

  private String vmPath() {
    return "/nodes/" + pveNode + "/" + type + "/" + vmid;
  }

  /** "running", "stopped" … */
  public String status() throws IOException {
    Map<String, Object> d = Json.obj(call("GET", vmPath() + "/status/current").get("data"));
    String s = Json.str(d, "status");
    return s == null ? I18n.tr("common.unknown") : s;
  }

  /**
   * Auslastung des Containers/der VM: {CPU in % aller zugeteilten Kerne, RAM belegt (MB), RAM gesamt (MB),
   * Platte in %}; fehlende Werte als NaN.
   */
  public double[] usage() throws IOException {
    Map<String, Object> d = Json.obj(call("GET", vmPath() + "/status/current").get("data"));
    double cpu = d.get("cpu") instanceof Number n ? n.doubleValue() * 100 : Double.NaN;
    double mem = d.get("mem") instanceof Number n ? n.doubleValue() / 1048576 : Double.NaN;
    double max = d.get("maxmem") instanceof Number n ? n.doubleValue() / 1048576 : Double.NaN;
    double disk = Double.NaN;
    if (d.get("disk") instanceof Number a && d.get("maxdisk") instanceof Number b && b.doubleValue() > 0) {
      disk = 100.0 * a.doubleValue() / b.doubleValue();
    }
    return new double[] {cpu, mem, max, disk};
  }

  public void start() throws IOException {
    call("POST", vmPath() + "/status/start");
  }

  /** Sauber herunterfahren (Proxmox wartet selbst auf den Container). */
  public void shutdown() throws IOException {
    call("POST", vmPath() + "/status/shutdown");
  }

  public String describe() {
    return I18n.tr("proxmoxclient.auf", "type", type, "vmid", vmid, "pveNode", pveNode);
  }
}
