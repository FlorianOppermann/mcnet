package de.oppermann.mcnet.discord;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.moderation.AuditLog;
import de.oppermann.mcnet.node.HostStats;
import de.oppermann.mcnet.server.HealthWatch;
import de.oppermann.mcnet.server.ManagedServer;
import de.oppermann.mcnet.server.ServerManager;
import de.oppermann.mcnet.social.NetworkChat;
import de.oppermann.mcnet.state.NetworkState;
import de.oppermann.mcnet.util.Msg;
import de.oppermann.mcnet.util.UserException;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;

/**
 * Discord-Bot nur über die REST-API (kein Gateway, keine Bibliothek):
 * Ereignisse und Minecraft-Chat → Kanal, Kanal → Minecraft per Polling,
 * und eine Status-Nachricht, die regelmäßig bearbeitet wird.
 */
public final class DiscordBot {

  /** Basis-URL (für Tests überschreibbar). */
  public static String api = "https://discord.com/api/v10";
  private static final String UA = "DiscordBot (https://github.com/FlorianOppermann/mcnet, 0.14)";

  private final ProxyServer proxy;
  private final ServerManager mgr;
  private final NetworkState state;
  private final Logger log;
  private final Path configFile;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
  /** Ein Thread für alles → Reihenfolge bleibt erhalten, Rate-Limits sind einfach. */
  private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
    Thread t = new Thread(r, "mcnet-discord");
    t.setDaemon(true);
    return t;
  });

  private volatile boolean enabled;
  private volatile String token;
  private volatile String chatChannel;
  private volatile String statusChannel;
  private volatile boolean bridgeChat;
  private volatile String botUserId;
  private volatile String lastMessageId;
  private volatile String statusMessageId;
  private volatile String lastError;
  private volatile String lastLoggedPollError;
  private volatile boolean warnedNoContent;
  private final List<ScheduledFuture<?>> tasks = new ArrayList<>();
  private volatile NetworkChat networkChat;
  private volatile java.util.function.Predicate<String> adminCheck = n -> false;
  /** Code → (Minecraft-Name, gültig bis). */
  private final Map<String, Map.Entry<String, Long>> linkCodes = new java.util.concurrent.ConcurrentHashMap<>();

  private volatile AuditLog audit;

  public void setAudit(AuditLog a) {
    this.audit = a;
  }

  public void setAdminCheck(java.util.function.Predicate<String> check) {
    this.adminCheck = check;
  }

  public boolean isEnabled() {
    return enabled;
  }

  /** 6-stelliger Code für !link (10 Minuten gültig). */
  public String createLinkCode(String mcName) {
    long now = System.currentTimeMillis();
    linkCodes.values().removeIf(e -> e.getValue() < now);
    String code;
    do {
      code = String.format("%06d", new java.security.SecureRandom().nextInt(1_000_000));
    } while (linkCodes.containsKey(code));
    linkCodes.put(code, Map.entry(mcName, now + 600_000));
    return code;
  }

  private void reply(String text) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("content", text);
    post(chatChannel, m);
  }

  /** !-Befehle aus dem Discord-Kanal. */
  void handleCommand(String authorId, String authorName, String content) {
    String[] a = content.substring(1).trim().split("\\s+");
    String cmd = a.length == 0 ? "" : a[0].toLowerCase(java.util.Locale.ROOT);
    String arg = a.length > 1 ? a[1].toLowerCase(java.util.Locale.ROOT) : null;
    switch (cmd) {
      case "help", "hilfe" -> reply("**mcnet-Befehle:** `!status` · `!start <server>` · `!stop <server>` · "
          + "`!restart <server> [sek]` · `!link <code>` · `!unlink`\nStart/Stop nur für verknüpfte Admins "
          + "(im Spiel `/mc link`).");
      case "status", "list" -> reply(shortStatus());
      case "link" -> {
        Map.Entry<String, Long> e = arg == null ? null : linkCodes.remove(arg);
        if (e == null || e.getValue() < System.currentTimeMillis()) {
          reply("❌ Code ungültig oder abgelaufen. Im Spiel `/mc link` eingeben.");
          return;
        }
        state.link(authorId, e.getKey());
        reply("✅ " + md(authorName) + " ist jetzt mit **" + md(e.getKey()) + "** verknüpft"
            + (adminCheck.test(e.getKey()) ? " (Admin)." : " (kein Admin – Start/Stop gehen nicht)."));
      }
      case "unlink" -> reply(state.unlink(authorId) ? "Verknüpfung entfernt." : "Du bist nicht verknüpft.");
      case "start", "stop", "restart" -> {
        String mc = state.linkedMinecraftName(authorId);
        if (mc == null) {
          reply("🔒 Erst verknüpfen: im Spiel `/mc link`, dann hier `!link <code>`.");
          return;
        }
        if (!adminCheck.test(mc)) {
          reply("🔒 " + md(mc) + " ist kein Admin.");
          return;
        }
        if (arg == null) {
          reply("Welcher Server? z. B. `!" + cmd + " de2`");
          return;
        }
        java.util.concurrent.CompletableFuture<?> f;
        AuditLog al = audit;
        if (al != null) {
          al.record(mc, AuditLog.DISCORD, cmd, arg, cmd.equals("restart") && a.length > 2 ? a[2] + " s" : null);
        }
        try {
          switch (cmd) {
            case "start" -> {
              reply("⏳ Starte **" + md(arg) + "** …");
              f = mgr.lifecycle().ensureRunning(arg);
            }
            case "stop" -> {
              reply("⏳ Stoppe **" + md(arg) + "** …");
              f = mgr.lifecycle().stop(arg, "über Discord von " + mc);
            }
            default -> {
              int sec = 30;
              if (a.length > 2) {
                try {
                  sec = Integer.parseInt(a[2]);
                } catch (NumberFormatException ignored) {
                  // Standard
                }
              }
              f = mgr.schedules().restart(arg, sec, "über Discord von " + mc);
            }
          }
        } catch (UserException ex) {
          reply("❌ " + md(ex.getMessage()));
          return;
        }
        f.whenComplete((v, err) -> {
          if (err != null) {
            reply("❌ " + md(Msg.unwrap(err).getMessage()));
          }
        });
      }
      default -> reply("Unbekannter Befehl – `!help`");
    }
  }

  private String shortStatus() {
    StringBuilder b = new StringBuilder("**" + proxy.getAllPlayers().size() + " Spieler online**\n");
    for (ManagedServer s : mgr.all()) {
      String st = mgr.isPending(s.name) ? "🟡 startet" : s.running
          ? "🟢 " + (s.registered == null ? 0 : s.registered.getPlayersConnected().size()) + " Spieler"
          : "⚫ schläft";
      b.append(st).append(" · **").append(md(s.name)).append("**\n");
    }
    if (mgr.all().isEmpty()) {
      b.append("_Noch keine Server._");
    }
    return b.toString();
  }

  public void setNetworkChat(NetworkChat c) {
    this.networkChat = c;
  }

  public DiscordBot(ProxyServer proxy, ServerManager mgr, NetworkState state, Logger log, Path dataDir) {
    this.proxy = proxy;
    this.mgr = mgr;
    this.state = state;
    this.log = log;
    this.configFile = dataDir.resolve("discord.properties");
  }

  // ---------------------------------------------------------------- Konfiguration

  /** Liest discord.properties (legt eine Vorlage an) und startet Polling + Status. */
  public synchronized String reload() {
    for (ScheduledFuture<?> f : tasks) {
      f.cancel(false);
    }
    tasks.clear();
    enabled = false;
    Properties p = new Properties();
    try {
      if (!Files.exists(configFile)) {
        Files.createDirectories(configFile.getParent());
        try (Writer w = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
          w.write("""
              # Discord-Anbindung für mcnet – nach Änderungen im Spiel: /mc discord reload
              enabled=false
              # Bot-Token aus dem Discord Developer Portal (Bot → Reset Token)
              token=
              # Kanal-ID für Chat und Ereignisse (Discord: Entwicklermodus an → Rechtsklick → ID kopieren)
              chat_channel=
              # Kanal-ID für die Live-Status-Nachricht (leer = gleicher Kanal wie oben)
              status_channel=
              # Chat zwischen Minecraft und Discord spiegeln
              bridge_chat=true
              """);
        }
      }
      try (Reader r = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
        p.load(r);
      }
    } catch (IOException e) {
      return "discord.properties nicht lesbar: " + e.getMessage();
    }
    token = p.getProperty("token", "").trim();
    chatChannel = p.getProperty("chat_channel", "").trim();
    String sc = p.getProperty("status_channel", "").trim();
    statusChannel = sc.isEmpty() ? chatChannel : sc;
    bridgeChat = Boolean.parseBoolean(p.getProperty("bridge_chat", "true").trim());
    statusMessageId = state.discordStatusMessage();
    if (!Boolean.parseBoolean(p.getProperty("enabled", "false").trim())) {
      return "Discord ist aus (enabled=false in " + configFile + ").";
    }
    if (token.isEmpty() || !chatChannel.matches("\\d{5,25}") || !statusChannel.matches("\\d{5,25}")) {
      return "Token oder Kanal-ID fehlt/ungültig in " + configFile;
    }
    enabled = true;
    exec.execute(this::init);
    tasks.add(exec.scheduleWithFixedDelay(this::poll, 5, 3, TimeUnit.SECONDS));
    tasks.add(exec.scheduleWithFixedDelay(this::updateStatus, 3, 30, TimeUnit.SECONDS));
    return "Discord aktiv (Kanal " + chatChannel + ").";
  }

  private void init() {
    try {
      Map<String, Object> me = Json.obj(Json.parse(call("GET", "/users/@me", null)));
      botUserId = Json.str(me, "id");
      // Startpunkt: neueste Nachricht, damit alte nicht erneut ins Spiel kommen
      List<Object> msgs = Json.arr(Json.parse(call("GET", "/channels/" + chatChannel + "/messages?limit=1", null)));
      lastMessageId = msgs.isEmpty() ? "0" : Json.str(Json.obj(msgs.get(0)), "id");
      log.info("Discord verbunden als " + Json.str(me, "username"));
      lastError = null;
    } catch (Exception e) {
      lastError = e.getMessage();
      log.warn("Discord-Start fehlgeschlagen: " + e.getMessage());
    }
  }

  public String statusText() {
    if (!enabled) {
      return "aus";
    }
    return lastError == null ? "verbunden (Bot-ID " + botUserId + ")" : "Fehler: " + lastError;
  }

  public void shutdown() {
    exec.shutdownNow();
  }

  // ---------------------------------------------------------------- HTTP

  private String call(String method, String path, String body) throws IOException, InterruptedException {
    for (int attempt = 0; attempt < 3; attempt++) {
      HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(api + path))
          .timeout(Duration.ofSeconds(20))
          .header("Authorization", "Bot " + token)
          .header("User-Agent", UA);
      if (body != null) {
        b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
      } else {
        b.method(method, HttpRequest.BodyPublishers.noBody());
      }
      HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() == 429) { // Rate-Limit: warten und nochmal
        double wait = 1;
        try {
          Object ra = Json.obj(Json.parse(r.body())).get("retry_after");
          if (ra instanceof Number n) {
            wait = n.doubleValue();
          }
        } catch (RuntimeException ignored) {
          // Standardwartezeit
        }
        Thread.sleep((long) (Math.min(wait, 30) * 1000) + 100);
        continue;
      }
      if (r.statusCode() / 100 != 2) {
        String msg = r.statusCode() == 401 ? "Token ungültig"
            : r.statusCode() == 403 ? "keine Rechte im Kanal (Lesen/Schreiben/Verlauf/Links einbetten)"
            : r.statusCode() == 404 ? "Kanal oder Nachricht nicht gefunden" : "HTTP " + r.statusCode();
        throw new IOException(msg + " (" + method + " " + path.replaceAll("\\?.*", "") + ")");
      }
      return r.body();
    }
    throw new IOException("Discord-Rate-Limit");
  }

  private void post(String channel, Map<String, Object> msg) {
    if (!enabled) {
      return;
    }
    msg.put("allowed_mentions", Map.of("parse", List.of())); // niemals @everyone o. Ä. pingen
    String body = Json.write(msg);
    exec.execute(() -> {
      try {
        call("POST", "/channels/" + channel + "/messages", body);
      } catch (Exception e) {
        lastError = e.getMessage();
        log.warn("Discord: " + e.getMessage());
      }
    });
  }

  /** Markdown von Discord entschärfen. */
  public static String md(String s) {
    return s.replaceAll("([\\\\*_~`|>#\\-\\[\\]()])", "\\\\$1");
  }

  // ---------------------------------------------------------------- Minecraft → Discord

  public void chat(String server, String player, String message) {
    if (!bridgeChat) {
      return;
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("content", "**[" + md(server) + "] " + md(player) + ":** " + md(message));
    post(chatChannel, m);
  }

  /** Ereignis mit optionalem Log-Auszug (als Codeblock). */
  public void event(String text, String logs) {
    Map<String, Object> m = new LinkedHashMap<>();
    String content = text;
    if (logs != null && !logs.isBlank()) {
      String l = logs.replace("```", "'''");
      if (l.length() > 1700) {
        l = l.substring(l.length() - 1700);
      }
      content += "\n```\n" + l.strip() + "\n```";
    }
    m.put("content", content);
    post(chatChannel, m);
  }

  // ---------------------------------------------------------------- Discord → Minecraft

  private void poll() {
    if (!enabled || lastMessageId == null) {
      return;
    }
    try {
      String body = call("GET", "/channels/" + chatChannel + "/messages?after=" + lastMessageId + "&limit=50", null);
      List<Object> msgs = new ArrayList<>(Json.arr(Json.parse(body)));
      // Discord liefert neueste zuerst → umdrehen
      java.util.Collections.reverse(msgs);
      for (Object o : msgs) {
        Map<String, Object> m = Json.obj(o);
        String id = Json.str(m, "id");
        if (id != null && compareIds(id, lastMessageId) > 0) {
          lastMessageId = id;
        }
        Map<String, Object> author = Json.obj(m.get("author"));
        if (Boolean.TRUE.equals(author.get("bot")) || m.get("webhook_id") != null
            || String.valueOf(author.get("id")).equals(botUserId)) {
          continue;
        }
        String raw = String.valueOf(m.getOrDefault("content", "")).strip();
        // "@Bot !link 123" geht auch ohne Message Content Intent – Erwähnung abschneiden
        if (botUserId != null) {
          for (String mention : new String[] {"<@" + botUserId + ">", "<@!" + botUserId + ">"}) {
            if (raw.startsWith(mention)) {
              raw = raw.substring(mention.length()).strip();
            }
          }
        }
        if (raw.isEmpty() && Json.arr(m.get("attachments")).isEmpty()
            && Json.arr(m.get("embeds")).isEmpty() && Json.arr(m.get("sticker_items")).isEmpty()
            && !warnedNoContent) {
          warnedNoContent = true;
          log.warn("Discord liefert Nachrichten ohne Text – im Developer Portal unter Bot → "
              + "\"Message Content Intent\" einschalten (oder den Bot erwähnen: @Bot !link <code>).");
        }
        if (raw.startsWith("!")) {
          log.info("Discord-Befehl von " + author.get("username") + ": " + raw.split("\\s+")[0]);
          Object gn0 = author.get("global_name");
          try {
            handleCommand(String.valueOf(author.get("id")),
                gn0 != null ? gn0.toString() : String.valueOf(author.get("username")), raw);
          } catch (RuntimeException ex) {
            log.warn("Discord-Befehl fehlgeschlagen: " + ex, ex);
            reply("❌ Interner Fehler: " + md(String.valueOf(ex.getMessage())));
          }
          continue;
        }
        String content = String.valueOf(m.getOrDefault("content", "")).replace('\n', ' ').strip();
        if (content.isEmpty()) {
          if (!Json.arr(m.get("attachments")).isEmpty()) {
            content = "[Anhang]";
          } else {
            continue;
          }
        }
        if (content.length() > 256) {
          content = content.substring(0, 256) + "…";
        }
        Object gn = author.get("global_name");
        String name = gn != null ? gn.toString() : String.valueOf(author.get("username"));
        if (bridgeChat) {
          broadcastFromDiscord(name, content);
        }
      }
      lastError = null;
      lastLoggedPollError = null;
    } catch (Exception e) {
      lastError = e.getMessage();
      if (!String.valueOf(e.getMessage()).equals(lastLoggedPollError)) {
        lastLoggedPollError = String.valueOf(e.getMessage());
        log.warn("Discord-Kanal lesen fehlgeschlagen: " + e.getMessage()
            + " – hat der Bot dort \"Nachrichtenverlauf lesen\"?");
      }
    }
  }

  private static int compareIds(String a, String b) {
    return a.length() != b.length() ? Integer.compare(a.length(), b.length()) : a.compareTo(b);
  }

  private void broadcastFromDiscord(String name, String text) {
    String line = "<dark_gray>[</dark_gray><blue>Discord</blue><dark_gray>]</dark_gray> <white>"
        + Msg.esc(name) + "</white><gray>:</gray> " + Msg.esc(text);
    for (Player p : proxy.getAllPlayers()) {
      String srv = NetworkChat.serverOf(p);
      NetworkChat nc = networkChat;
      if (srv != null && !state.isChatExcluded(srv) && (nc == null || !nc.isLocal(p.getUniqueId()))) {
        p.sendRichMessage(line);
      }
    }
  }

  // ---------------------------------------------------------------- Live-Status

  private void updateStatus() {
    if (!enabled) {
      return;
    }
    try {
      Map<String, Object> msg = new LinkedHashMap<>();
      msg.put("content", "");
      msg.put("embeds", List.of(statusEmbed()));
      String body = Json.write(msg);
      if (statusMessageId != null) {
        try {
          call("PATCH", "/channels/" + statusChannel + "/messages/" + statusMessageId, body);
          return;
        } catch (IOException e) {
          if (!e.getMessage().startsWith("Kanal oder Nachricht")) {
            throw e;
          }
          statusMessageId = null; // gelöscht → neu anlegen
        }
      }
      String res = call("POST", "/channels/" + statusChannel + "/messages", body);
      statusMessageId = Json.str(Json.obj(Json.parse(res)), "id");
      state.setDiscordStatusMessage(statusMessageId);
    } catch (Exception e) {
      lastError = e.getMessage();
    }
  }

  private Map<String, Object> statusEmbed() {
    StringBuilder d = new StringBuilder();
    Optional<RegisteredServer> lobby = proxy.getServer(mgr.settings().lobbyServer());
    d.append("🏠 **Lobby** · ").append(lobby.map(l -> l.getPlayersConnected().size()).orElse(0))
        .append(" Spieler\n");
    int running = 0;
    for (ManagedServer s : mgr.all()) {
      String icon;
      String text;
      if (mgr.isPending(s.name)) {
        icon = "🟡";
        text = "startet";
      } else if (s.running) {
        icon = "🟢";
        int n = s.registered == null ? 0 : s.registered.getPlayersConnected().size();
        text = n + " Spieler";
        running++;
      } else {
        icon = "⚫";
        text = "schläft";
      }
      String type = s.pack != null ? "Modpack (" + s.loader + " " + s.version + ")" : s.type.id() + " " + s.version;
      String use = HealthWatch.usageText(s);
      d.append(icon).append(" **").append(md(s.name)).append("** · ").append(text)
          .append(" · ").append(md(type)).append(use.isEmpty() ? "" : " · " + use).append('\n');
    }
    if (mgr.all().isEmpty()) {
      d.append("_Noch keine Server._\n");
    }
    HostStats.Mem hm = HostStats.memory();
    if (hm != null) {
      d.append("\n💾 Server-RAM: ").append(HostStats.gb(hm.availableMb())).append(" frei von ")
          .append(HostStats.gb(hm.totalMb()));
    }
    String addr = state.address();
    if (addr != null) {
      d.append("\nAdresse: `").append(addr).append('`');
    }
    Map<String, Object> e = new LinkedHashMap<>();
    e.put("title", "mcnet – " + proxy.getAllPlayers().size() + " Spieler online");
    e.put("description", d.toString());
    e.put("color", running > 0 ? 0x2ecc71 : 0x95a5a6);
    e.put("footer", Map.of("text", running + " von max. " + mgr.settings().maxRunning() + " Servern laufen"));
    e.put("timestamp", Instant.now().toString());
    return e;
  }
}
