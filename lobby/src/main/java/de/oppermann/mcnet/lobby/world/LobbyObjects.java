package de.oppermann.mcnet.lobby.world;

import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.common.Json;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

/** NPCs, Portale und Orte der Lobby – gespeichert in objects.json. */
public final class LobbyObjects {

  /** Ziel: "server:&lt;name&gt;" oder "warp:&lt;name&gt;". */
  public record Target(String kind, String name) {
    public static Target parse(String s) {
      int c = s == null ? -1 : s.indexOf(':');
      if (c <= 0) {
        throw new IllegalArgumentException(I18n.tr("lobbyobjects.ziel_muss_server_oder_warp"));
      }
      String kind = s.substring(0, c).toLowerCase(Locale.ROOT);
      String name = s.substring(c + 1).toLowerCase(Locale.ROOT);
      if (!(kind.equals("server") || kind.equals("warp")) || !name.matches("[a-z0-9_\\-]{1,24}")) {
        throw new IllegalArgumentException(I18n.tr("lobbyobjects.ziel_muss_server_oder_warp"));
      }
      return new Target(kind, name);
    }

    public String id() {
      return kind + ":" + name;
    }
  }

  public static final class Npc {
    public String id;
    public Loc loc;
    public String skin;
    public Target target;
  }

  public static final class Portal {
    public String id;
    public String world;
    public int x1;
    public int y1;
    public int z1;
    public int x2;
    public int y2;
    public int z2;
    public Target target;

    boolean contains(Location l) {
      if (!l.getWorld().getName().equals(world)) {
        return false;
      }
      int x = l.getBlockX();
      int y = l.getBlockY();
      int z = l.getBlockZ();
      return x >= Math.min(x1, x2) && x <= Math.max(x1, x2)
          && y >= Math.min(y1, y2) && y <= Math.max(y1, y2)
          && z >= Math.min(z1, z2) && z <= Math.max(z1, z2);
    }

    /** Mitte über dem Portal (für das Hologramm). */
    public Location top() {
      World w = Bukkit.getWorld(world);
      return w == null ? null : new Location(w, (x1 + x2) / 2.0 + 0.5,
          Math.max(y1, y2) + 1.6, (z1 + z2) / 2.0 + 0.5, 0f, 0f);
    }
  }

  /** Gespeicherte Position (unabhängig davon, ob die Welt gerade geladen ist). */
  public record Loc(String world, double x, double y, double z, float yaw, float pitch) {
    public static Loc of(Location l) {
      return new Loc(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
    }

    public Location toLocation() {
      World w = Bukkit.getWorld(world);
      return w == null ? null : new Location(w, x, y, z, yaw, pitch);
    }

    public Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("world", world);
      m.put("x", x);
      m.put("y", y);
      m.put("z", z);
      m.put("yaw", (double) yaw);
      m.put("pitch", (double) pitch);
      return m;
    }

    public static Loc fromJson(Object o) {
      Map<String, Object> m = Json.obj(o);
      return new Loc(String.valueOf(m.get("world")), num(m.get("x")), num(m.get("y")),
          num(m.get("z")), (float) num(m.get("yaw")), (float) num(m.get("pitch")));
    }
  }

  private static double num(Object o) {
    return o instanceof Number n ? n.doubleValue() : 0;
  }

  public final Map<String, Npc> npcs = new LinkedHashMap<>();
  public final Map<String, Portal> portals = new LinkedHashMap<>();
  public final Map<String, Loc> warps = new LinkedHashMap<>();
  /** Bestenlisten-Hologramme: ID → Position. */
  public final Map<String, Loc> boards = new LinkedHashMap<>();
  private final File file;
  private final Logger log;
  private int nextId = 1;

  public LobbyObjects(File file, Logger log) {
    this.file = file;
    this.log = log;
    load();
  }

  public String newId(String prefix) {
    String id;
    do {
      id = prefix + (nextId++);
    } while (npcs.containsKey(id) || portals.containsKey(id) || boards.containsKey(id));
    return id;
  }

  private void load() {
    if (!file.exists()) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
      for (Object o : Json.arr(root.get("npcs"))) {
        Map<String, Object> m = Json.obj(o);
        Npc n = new Npc();
        n.id = String.valueOf(m.get("id"));
        n.loc = Loc.fromJson(m.get("loc"));
        n.skin = String.valueOf(m.getOrDefault("skin", "Steve"));
        n.target = Target.parse(String.valueOf(m.get("target")));
        npcs.put(n.id, n);
      }
      for (Object o : Json.arr(root.get("portals"))) {
        Map<String, Object> m = Json.obj(o);
        Portal p = new Portal();
        p.id = String.valueOf(m.get("id"));
        p.world = String.valueOf(m.get("world"));
        p.x1 = (int) num(m.get("x1"));
        p.y1 = (int) num(m.get("y1"));
        p.z1 = (int) num(m.get("z1"));
        p.x2 = (int) num(m.get("x2"));
        p.y2 = (int) num(m.get("y2"));
        p.z2 = (int) num(m.get("z2"));
        p.target = Target.parse(String.valueOf(m.get("target")));
        portals.put(p.id, p);
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("warps")).entrySet()) {
        warps.put(e.getKey(), Loc.fromJson(e.getValue()));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("boards")).entrySet()) {
        boards.put(e.getKey(), Loc.fromJson(e.getValue()));
      }
      nextId = (int) num(root.get("nextId"));
      if (nextId < 1) {
        nextId = 1;
      }
    } catch (IOException | RuntimeException e) {
      log.warning("objects.json nicht lesbar: " + e.getMessage());
    }
  }

  public void save() {
    Map<String, Object> root = new LinkedHashMap<>();
    List<Object> n = new ArrayList<>();
    for (Npc x : npcs.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", x.id);
      m.put("loc", x.loc.toJson());
      m.put("skin", x.skin);
      m.put("target", x.target.id());
      n.add(m);
    }
    List<Object> p = new ArrayList<>();
    for (Portal x : portals.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", x.id);
      m.put("world", x.world);
      m.put("x1", x.x1);
      m.put("y1", x.y1);
      m.put("z1", x.z1);
      m.put("x2", x.x2);
      m.put("y2", x.y2);
      m.put("z2", x.z2);
      m.put("target", x.target.id());
      p.add(m);
    }
    Map<String, Object> w = new LinkedHashMap<>();
    for (Map.Entry<String, Loc> e : warps.entrySet()) {
      w.put(e.getKey(), e.getValue().toJson());
    }
    root.put("npcs", n);
    root.put("portals", p);
    root.put("warps", w);
    Map<String, Object> b = new LinkedHashMap<>();
    for (Map.Entry<String, Loc> e : boards.entrySet()) {
      b.put(e.getKey(), e.getValue().toJson());
    }
    root.put("boards", b);
    root.put("nextId", nextId);
    try {
      Files.createDirectories(file.getParentFile().toPath());
      Files.writeString(file.toPath(), Json.write(root), StandardCharsets.UTF_8);
    } catch (IOException e) {
      log.warning("objects.json nicht speicherbar: " + e.getMessage());
    }
  }
}
