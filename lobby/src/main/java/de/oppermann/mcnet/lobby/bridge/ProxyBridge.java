package de.oppermann.mcnet.lobby.bridge;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.ui.Lang;
import de.oppermann.mcnet.lobby.ui.Text;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.bukkit.entity.Player;

/**
 * Anfragen an das mcnet-Plugin auf Velocity über den Kanal "mcnet:main".
 * Velocity prüft alle Rechte; hier wird nur gefragt und angezeigt.
 */
public final class ProxyBridge {

  private record Pending(UUID player, Consumer<Map<String, Object>> onData, long sentAt) {
  }

  private final LobbyPlugin plugin;
  private final AtomicInteger seq = new AtomicInteger();
  private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();

  public ProxyBridge(LobbyPlugin plugin) {
    this.plugin = plugin;
  }

  /** Fragt Daten ab; onData läuft im Hauptthread, sobald Velocity antwortet. */
  public void request(Player p, String action, Map<String, Object> params,
      Consumer<Map<String, Object>> onData) {
    cleanup();
    int id = seq.incrementAndGet();
    Map<String, Object> msg = new LinkedHashMap<>();
    if (params != null) {
      msg.putAll(params);
    }
    msg.put("id", id);
    msg.put("action", action);
    pending.put(id, new Pending(p.getUniqueId(), onData, System.currentTimeMillis()));
    p.sendPluginMessage(plugin, LobbyPlugin.CHANNEL, Json.write(msg).getBytes(StandardCharsets.UTF_8));
  }

  /** Führt /mc &lt;args&gt; auf Velocity aus (Rückmeldungen kommen als Chat-Nachricht). */
  public void cmd(Player p, String... args) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("args", List.of(args));
    request(p, "cmd", params, null);
  }

  public void receive(Player p, byte[] data) {
    Map<String, Object> res;
    try {
      res = Json.obj(Json.parse(new String(data, StandardCharsets.UTF_8)));
    } catch (RuntimeException e) {
      plugin.getLogger().warning("Ungültige Antwort von Velocity: " + e.getMessage());
      return;
    }
    Lang.fromProxy(p, res.get("lang"), res.get("langDefault"));
    Lang.run(p, () -> handle(p, res));
  }

  private void handle(Player p, Map<String, Object> res) {
    if (res.get("event") != null) {
      // Velocity meldet sich von selbst, z. B. nach einem Mute: Infos neu holen
      if ("refresh".equals(res.get("event"))) {
        plugin.withMeta(p, m -> { });
      } else if ("lang".equals(res.get("event"))) {
        // Sprache gewechselt (/lang): Gegenstände mit neuen Namen
        plugin.restoreItems(p);
      } else if ("setup".equals(res.get("event"))) {
        plugin.menus().setupMenus().openSetup(p);
      }
      return;
    }
    Object re = res.get("re");
    Pending pd = re instanceof Number n ? pending.remove(n.intValue()) : null;
    if (!Boolean.TRUE.equals(res.get("ok"))) {
      p.sendRichMessage(Text.PREFIX + I18n.tr("proxybridge.text", "res", Text.esc(String.valueOf(res.get("error")))));
      return;
    }
    if (pd != null && pd.onData() != null) {
      pd.onData().accept(Json.obj(res.get("data")));
    }
  }

  public void forget(UUID player) {
    pending.values().removeIf(pd -> pd.player().equals(player));
  }

  private void cleanup() {
    long limit = System.currentTimeMillis() - 60_000;
    for (Iterator<Pending> it = pending.values().iterator(); it.hasNext(); ) {
      if (it.next().sentAt() < limit) {
        it.remove();
      }
    }
  }
}
