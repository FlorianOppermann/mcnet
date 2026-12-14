package de.oppermann.mcnet.lobby.world;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.ui.Text;
import de.oppermann.mcnet.lobby.world.LobbyObjects.Loc;
import de.oppermann.mcnet.lobby.world.LobbyObjects.Npc;
import de.oppermann.mcnet.lobby.world.LobbyObjects.Portal;
import de.oppermann.mcnet.lobby.world.LobbyObjects.Target;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;

/**
 * Lebendige Lobby-Objekte: NPCs (Mannequins mit Skin), Portale (Bereiche) und Hologramme
 * mit Live-Status. Alle Entities sind nicht persistent und werden bei Bedarf neu gespawnt.
 */
public final class WorldObjects {

  public static final String TAG = "mcnet";
  private static final double LOOK_RADIUS_SQ = 10 * 10;

  private final LobbyPlugin plugin;
  public final LobbyObjects data;

  private final Map<String, Mannequin> npcEntities = new HashMap<>();
  private final Map<String, TextDisplay> holograms = new HashMap<>();
  /** Entity-UUID → NPC-ID für Klicks. */
  private final Map<UUID, String> npcByEntity = new HashMap<>();
  private final Map<UUID, Long> portalCooldown = new ConcurrentHashMap<>();
  /** Letzter bekannter Server-Status von Velocity (Name → Daten). */
  private volatile Map<String, Map<String, Object>> status = Map.of();

  /** Text der Bestenliste (von Velocity, jede Minute neu). */
  private volatile String boardText = I18n.tr("worldobjects.bestenliste");

  private int statusCalls;

  public WorldObjects(LobbyPlugin plugin, LobbyObjects data) {
    this.plugin = plugin;
    this.data = data;
  }

  // ---------------------------------------------------------------- Lebenszyklus

  public void start() {
    removeStrays();
    Bukkit.getScheduler().runTaskTimer(plugin, this::maintain, 20L, 40L);
    Bukkit.getScheduler().runTaskTimer(plugin, this::lookAtPlayers, 40L, 4L);
    Bukkit.getScheduler().runTaskTimer(plugin, this::refreshStatus, 60L, 100L);
  }

  /** Reste von früheren Läufen entfernen. */
  private void removeStrays() {
    for (World w : Bukkit.getWorlds()) {
      for (Entity e : w.getEntities()) {
        if (e.getScoreboardTags().contains(TAG)) {
          e.remove();
        }
      }
    }
  }

  /** Fehlende Entities spawnen (z. B. nach Chunk-Laden) – alle 2 s. */
  private void maintain() {
    for (Npc n : data.npcs.values()) {
      Location l = n.loc.toLocation();
      if (l == null || !l.isChunkLoaded()) {
        continue;
      }
      Mannequin m = npcEntities.get(n.id);
      if (m == null || !m.isValid()) {
        spawnNpc(n, l);
      }
      ensureHologram("npc:" + n.id, l.clone().add(0, 2.35, 0), n.target);
    }
    for (Portal p : data.portals.values()) {
      Location top = p.top();
      if (top != null && top.isChunkLoaded()) {
        ensureHologram("portal:" + p.id, top, p.target);
      }
    }
    for (Map.Entry<String, Loc> b : data.boards.entrySet()) {
      Location l = b.getValue().toLocation();
      if (l != null && l.isChunkLoaded()) {
        ensureText("board:" + b.getKey(), l, boardText);
      }
    }
  }

  public static String boardText(List<Object> top) {
    return boardText(null, top);
  }

  public static String boardText(String title, List<Object> top) {
    StringBuilder b = new StringBuilder(I18n.tr("worldobjects.bestenliste_2"))
        .append(title == null ? I18n.tr("worldobjects.spielzeit_im_netzwerk") : Text.esc(title)).append("</gray>");
    int rank = 1;
    for (Object o : top) {
      Map<String, Object> e = Json.obj(o);
      String color = rank == 1 ? "<yellow>" : rank == 2 ? "<white>" : rank == 3 ? "<gold>" : "<gray>";
      b.append("\n").append(color).append(rank).append(". ").append(Text.esc(String.valueOf(e.get("name"))))
          .append("</").append(color.substring(1)).append(" <dark_gray>–</dark_gray> <aqua>")
          .append(e.get("text")).append("</aqua>");
      rank++;
    }
    if (top.isEmpty()) {
      b.append(I18n.tr("worldobjects.noch_keine_daten"));
    }
    return b.toString();
  }

  private void ensureText(String key, Location l, String text) {
    TextDisplay d = holograms.get(key);
    if (d == null || !d.isValid()) {
      d = l.getWorld().spawn(l, TextDisplay.class, e -> {
        e.setPersistent(false);
        e.addScoreboardTag(TAG);
        e.setBillboard(Display.Billboard.CENTER);
      });
      holograms.put(key, d);
    }
    d.text(Text.mm(text));
  }

  private void spawnNpc(Npc n, Location l) {
    Mannequin m = l.getWorld().spawn(l, Mannequin.class, e -> {
      e.setPersistent(false);
      e.addScoreboardTag(TAG);
      e.setInvulnerable(true);
      e.setGravity(false);
      e.setSilent(true);
      e.setCollidable(false);
      e.setImmovable(true);
      e.setDescription(null);
      e.setProfile(ResolvableProfile.resolvableProfile().name(n.skin).build());
    });
    npcEntities.put(n.id, m);
    npcByEntity.put(m.getUniqueId(), n.id);
  }

  private void ensureHologram(String key, Location l, Target t) {
    TextDisplay d = holograms.get(key);
    if (d == null || !d.isValid()) {
      d = l.getWorld().spawn(l, TextDisplay.class, e -> {
        e.setPersistent(false);
        e.addScoreboardTag(TAG);
        e.setBillboard(Display.Billboard.CENTER);
      });
      holograms.put(key, d);
    }
    d.text(Text.mm(hologramText(t)));
  }

  /** Alles entfernen und neu aufbauen (nach Änderungen). */
  public void rebuild() {
    for (Mannequin m : npcEntities.values()) {
      m.remove();
    }
    for (TextDisplay d : holograms.values()) {
      d.remove();
    }
    npcEntities.clear();
    holograms.clear();
    npcByEntity.clear();
    maintain();
  }

  // ---------------------------------------------------------------- Status & Hologramm-Text

  private void refreshStatus() {
    Collection<? extends Player> online = Bukkit.getOnlinePlayers();
    if (online.isEmpty()) {
      return; // Plugin-Messages brauchen einen Spieler als "Leitung"
    }
    Player carrier = online.iterator().next();
    // Hologramme und Scoreboard sehen alle gleich: Netzwerk-Standardsprache, nicht die des "carrier"
    plugin.bridge().request(carrier, "servers", null, d -> I18n.run(I18n.defaultLanguage(), () -> {
      Map<String, Map<String, Object>> m = new HashMap<>();
      for (Object o : Json.arr(d.get("servers"))) {
        Map<String, Object> s = Json.obj(o);
        m.put(String.valueOf(s.get("name")), s);
      }
      status = m;
      plugin.hud().update(d);
      maintain();
    }));
    if (!data.boards.isEmpty() && statusCalls++ % 12 == 0) { // etwa jede Minute
      plugin.bridge().request(carrier, "stats", null, d -> I18n.run(I18n.defaultLanguage(), () -> {
        boardText = boardText(d.get("title") == null ? null : String.valueOf(d.get("title")), Json.arr(d.get("top")));
        maintain();
      }));
    }
  }

  private String hologramText(Target t) {
    if (t.kind().equals("warp")) {
      return "<aqua><b>" + Text.esc(t.name()) + "</b></aqua>";
    }
    Map<String, Object> s = status.get(t.name());
    StringBuilder b = new StringBuilder("<aqua><b>" + Text.esc(t.name()) + "</b></aqua>");
    if (s == null) {
      return b.append("\n<dark_gray>…</dark_gray>").toString();
    }
    String st = String.valueOf(s.get("status"));
    Object players = s.getOrDefault("players", 0);
    b.append('\n').append(switch (st) {
      case "running" -> I18n.tr("worldobjects.laeuft_spieler", "players", players);
      case "starting" -> I18n.tr("worldobjects.startet");
      case "busy" -> I18n.tr("worldobjects.wird_gestoppt");
      default -> I18n.tr("worldobjects.schlaeft_klick_weckt_ihn");
    });
    if (s.get("maintenance") != null) {
      Map<String, Object> m = Json.obj(s.get("maintenance"));
      b.append(I18n.tr("worldobjects.wartung")).append(Text.esc(String.valueOf(m.get("untilText")))).append("</red>");
    }
    if (s.containsKey("directOnly")) {
      b.append("\n<yellow>").append(Text.esc(String.valueOf(s.get("software"))))
          .append(I18n.tr("worldobjects.direkt")).append(Text.esc(String.valueOf(s.get("direct")))).append("</gray>");
    } else if (s.containsKey("modded")) {
      b.append("\n<yellow>").append(s.containsKey("pack") ? I18n.tr("worldobjects.modpack") : I18n.tr("worldobjects.mod_server"))
          .append("</yellow> <gray>(").append(s.get("loader")).append(' ')
          .append(s.get("version")).append(I18n.tr("worldobjects.eigener_client_noetig"));
    } else {
      b.append("\n<gray>").append(s.get("type")).append(' ').append(s.get("version"))
          .append("</gray>");
    }
    return b.toString();
  }

  // ---------------------------------------------------------------- NPCs schauen Spieler an

  private void lookAtPlayers() {
    for (Map.Entry<String, Mannequin> e : npcEntities.entrySet()) {
      Mannequin m = e.getValue();
      Npc n = data.npcs.get(e.getKey());
      if (n == null || m == null || !m.isValid()) {
        continue;
      }
      Location eye = m.getLocation().add(0, 1.62, 0);
      Player nearest = null;
      double best = LOOK_RADIUS_SQ;
      for (Player p : m.getWorld().getPlayers()) {
        double d = p.getLocation().distanceSquared(eye);
        if (d < best) {
          best = d;
          nearest = p;
        }
      }
      if (nearest == null) {
        m.setRotation(n.loc.yaw(), n.loc.pitch());
        continue;
      }
      Location target = nearest.getLocation().add(0, 1.62, 0);
      double dx = target.getX() - eye.getX();
      double dy = target.getY() - eye.getY();
      double dz = target.getZ() - eye.getZ();
      float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
      float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
      m.setRotation(yaw, pitch);
    }
  }

  // ---------------------------------------------------------------- Auslösen

  public boolean isNpc(Entity e) {
    return npcByEntity.containsKey(e.getUniqueId());
  }

  /** Spieler hat einen NPC angeklickt. */
  public void clickNpc(Player p, Entity e) {
    String id = npcByEntity.get(e.getUniqueId());
    Npc n = id == null ? null : data.npcs.get(id);
    if (n != null && cooldownOk(p, 1000)) {
      trigger(p, n.target, false);
    }
  }

  /** Bei jeder Bewegung über eine Blockgrenze: steht der Spieler in einem Portal? */
  public void checkPortals(Player p, Location to) {
    for (Portal portal : data.portals.values()) {
      if (portal.contains(to)) {
        if (cooldownOk(p, 4000)) {
          trigger(p, portal.target, true);
        }
        return;
      }
    }
  }

  private boolean cooldownOk(Player p, long ms) {
    long now = System.currentTimeMillis();
    Long last = portalCooldown.get(p.getUniqueId());
    if (last != null && now - last < ms) {
      return false;
    }
    portalCooldown.put(p.getUniqueId(), now);
    return true;
  }

  private void trigger(Player p, Target t, boolean fromPortal) {
    if (t.kind().equals("warp")) {
      Loc w = data.warps.get(t.name());
      Location l = w == null ? null : w.toLocation();
      if (l == null) {
        p.sendRichMessage(Text.PREFIX + I18n.tr("worldobjects.den_ort_gibt_es_nicht", "t", Text.esc(t.name())));
        return;
      }
      p.setFallDistance(0f);
      p.teleport(l);
      return;
    }
    if (fromPortal) {
      // kurz zurückschubsen, damit man nicht im Portal stehen bleibt, während der Server startet
      p.setVelocity(p.getLocation().getDirection().multiply(-0.7).setY(0.35));
    }
    plugin.bridge().cmd(p, "join", t.name());
  }

  public void forget(UUID player) {
    portalCooldown.remove(player);
  }

  // ---------------------------------------------------------------- Verwaltung

  public List<String> targetIds() {
    List<String> out = new ArrayList<>();
    for (String s : status.keySet()) {
      out.add("server:" + s);
    }
    for (String w : data.warps.keySet()) {
      out.add("warp:" + w);
    }
    out.sort(null);
    return out;
  }

  /** Bekannte Server aus dem letzten Status-Abgleich übernehmen (für Zielauswahl). */
  public void updateStatus(Map<String, Object> serversData) {
    Map<String, Map<String, Object>> m = new HashMap<>();
    for (Object o : Json.arr(serversData.get("servers"))) {
      Map<String, Object> s = Json.obj(o);
      m.put(String.valueOf(s.get("name")), s);
    }
    status = m;
  }

  public String createNpc(Location at, String skin, Target target) {
    Npc n = new Npc();
    n.id = data.newId("npc");
    n.loc = Loc.of(at);
    n.skin = skin;
    n.target = target;
    data.npcs.put(n.id, n);
    data.save();
    rebuild();
    return n.id;
  }

  public String createPortal(Location a, Location b, Target target) {
    if (!a.getWorld().getName().equals(b.getWorld().getName())) {
      throw new IllegalArgumentException(I18n.tr("worldobjects.beide_ecken_muessen_in_derselben"));
    }
    Portal p = new Portal();
    p.id = data.newId("portal");
    p.world = a.getWorld().getName();
    p.x1 = a.getBlockX();
    p.y1 = a.getBlockY();
    p.z1 = a.getBlockZ();
    p.x2 = b.getBlockX();
    p.y2 = b.getBlockY();
    p.z2 = b.getBlockZ();
    long volume = (long) (Math.abs(p.x1 - p.x2) + 1) * (Math.abs(p.y1 - p.y2) + 1)
        * (Math.abs(p.z1 - p.z2) + 1);
    if (volume > 2000) {
      throw new IllegalArgumentException(I18n.tr("worldobjects.bereich_ist_zu_gross_bloecke", "volume", volume));
    }
    p.target = target;
    data.portals.put(p.id, p);
    data.save();
    rebuild();
    return p.id;
  }

  public void setWarp(String name, Location at) {
    data.warps.put(name, Loc.of(at));
    data.save();
    rebuild();
  }

  public void remove(String id) {
    if (data.npcs.remove(id) != null || data.portals.remove(id) != null || data.warps.remove(id) != null) {
      data.save();
      rebuild();
    }
  }

  public void moveNpc(String id, Location to) {
    Npc n = data.npcs.get(id);
    if (n != null) {
      n.loc = Loc.of(to);
      data.save();
      rebuild();
    }
  }

  public void setNpcSkin(String id, String skin) {
    Npc n = data.npcs.get(id);
    if (n != null) {
      n.skin = skin;
      data.save();
      rebuild();
    }
  }

  public void setTarget(String id, Target t) {
    Npc n = data.npcs.get(id);
    Portal p = data.portals.get(id);
    if (n != null) {
      n.target = t;
    } else if (p != null) {
      p.target = t;
    } else {
      return;
    }
    data.save();
    rebuild();
  }

  /** Portal, in dem der Spieler gerade steht (oder null). */
  public Portal portalAt(Location l) {
    for (Portal p : data.portals.values()) {
      if (p.contains(l)) {
        return p;
      }
    }
    return null;
  }

  /** Nächster NPC im Umkreis von 4 Blöcken (oder null). */
  public Npc npcNear(Location l) {
    Npc best = null;
    double bestD = 16;
    for (Npc n : data.npcs.values()) {
      Location nl = n.loc.toLocation();
      if (nl != null && nl.getWorld().getName().equals(l.getWorld().getName())) {
        double d = nl.distanceSquared(l);
        if (d < bestD) {
          bestD = d;
          best = n;
        }
      }
    }
    return best;
  }
}
