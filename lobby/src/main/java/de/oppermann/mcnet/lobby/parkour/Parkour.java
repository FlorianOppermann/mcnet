package de.oppermann.mcnet.lobby.parkour;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.lobby.LobbyPlugin;
import de.oppermann.mcnet.lobby.ui.Text;
import de.oppermann.mcnet.lobby.world.LobbyObjects.Loc;
import de.oppermann.mcnet.lobby.world.WorldObjects;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;

/**
 * Parkour-Strecken in der Lobby: Start, Checkpoints und Ziel sind Druckplatten
 * (per Admin-Menü gesetzt). Mit Zeitmessung, Rücksetzen zum Checkpoint nach einem
 * Sturz, Bestzeiten pro Spieler und einer Bestenliste als Hologramm.
 */
public final class Parkour {

  public static final Material START_PLATE = Material.LIGHT_WEIGHTED_PRESSURE_PLATE;
  public static final Material CHECKPOINT_PLATE = Material.HEAVY_WEIGHTED_PRESSURE_PLATE;
  static final Material FINISH_PLATE = Material.LIGHT_WEIGHTED_PRESSURE_PLATE;
  static final int SLOT_CHECKPOINT = 0;
  static final int SLOT_RESTART = 1;
  static final int SLOT_QUIT = 2;
  public static final Material ITEM_CHECKPOINT = Material.RECOVERY_COMPASS;
  static final Material ITEM_RESTART = Material.CLOCK;
  public static final Material ITEM_QUIT = Material.BARRIER;

  /** Bestzeit eines Spielers auf einer Strecke. */
  public record Best(String name, long ms, long at) {
  }

  public static final class Course {
    public String id;
    public String name;
    public boolean enabled = true;
    public Loc start;
    public final List<Loc> checkpoints = new ArrayList<>();
    public Loc finish;
    public Loc board;
    /** Unterhalb dieser Höhe gilt man als gestürzt (null = automatisch). */
    public Double fallY;
    /** UUID → Bestzeit. */
    public final Map<String, Best> records = new LinkedHashMap<>();

    public boolean complete() {
      return start != null && finish != null;
    }

    /** Sortierte Bestenliste. */
    public List<Map.Entry<String, Best>> top(int n) {
      List<Map.Entry<String, Best>> l = new ArrayList<>(records.entrySet());
      l.sort((a, b) -> a.getValue().ms() != b.getValue().ms() ? Long.compare(a.getValue().ms(), b.getValue().ms())
          : Long.compare(a.getValue().at(), b.getValue().at()));
      return l.size() > n ? l.subList(0, n) : l;
    }

    public Best record() {
      List<Map.Entry<String, Best>> t = top(1);
      return t.isEmpty() ? null : t.get(0).getValue();
    }

    double autoFallY() {
      double min = Double.MAX_VALUE;
      for (Loc l : points()) {
        min = Math.min(min, Math.floor(l.y()));
      }
      return min == Double.MAX_VALUE ? -1e9 : min - 4;
    }

    public double effectiveFallY() {
      return fallY != null ? fallY : autoFallY();
    }

    List<Loc> points() {
      List<Loc> l = new ArrayList<>();
      if (start != null) {
        l.add(start);
      }
      l.addAll(checkpoints);
      if (finish != null) {
        l.add(finish);
      }
      return l;
    }
  }

  /** Wo liegt eine Druckplatte? kind: 'S' Start, 'C' Checkpoint, 'F' Ziel. */
  record Point(String course, char kind, int index) {
  }

  /** Ein laufender Versuch. */
  public static final class Run {
    final Player player;
    final String course;
    public long startMs;
    /** Index des nächsten Checkpoints (= Anzahl erreichter). */
    public int next;
    Loc respawn;
    public int fails;
    long lastHint;
    String lastHintText;

    Run(Player player, String course, long startMs, Loc respawn) {
      this.player = player;
      this.course = course;
      this.startMs = startMs;
      this.respawn = respawn;
    }
  }

  private final LobbyPlugin plugin;
  private final File file;
  private final Logger log;
  public final Map<String, Course> courses = new LinkedHashMap<>();
  private final Map<String, Point> points = new HashMap<>();
  private final Map<UUID, Run> runs = new ConcurrentHashMap<>();
  private final Map<String, TextDisplay> holos = new HashMap<>();
  private final Set<UUID> ownTeleport = ConcurrentHashMap.newKeySet();

  public Parkour(LobbyPlugin plugin, File file, Logger log) {
    this.plugin = plugin;
    this.file = file;
    this.log = log;
    load();
    reindex();
  }

  public void start() {
    Bukkit.getScheduler().runTaskTimer(plugin, this::showTimers, 20L, 2L);
    Bukkit.getScheduler().runTaskTimer(plugin, this::maintain, 40L, 40L);
  }

  // ================================================================ Zeit & Texte

  /** 83456 → "1:23.45". */
  public static String time(long ms) {
    long cs = Math.max(0, ms) / 10;
    return String.format(Locale.ROOT, "%d:%02d.%02d", cs / 6000, (cs / 100) % 60, cs % 100);
  }

  static String key(String world, double x, double y, double z) {
    return world + ":" + (int) Math.floor(x) + ":" + (int) Math.floor(y) + ":" + (int) Math.floor(z);
  }

  static String key(Loc l) {
    return key(l.world(), l.x(), l.y(), l.z());
  }

  static String key(Location l) {
    return key(l.getWorld().getName(), l.getX(), l.getY(), l.getZ());
  }

  /** Name → ID: Kleinbuchstaben, Leerzeichen zu "-". */
  public static String idOf(String name) {
    return name.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", "-");
  }

  public static boolean validName(String name) {
    return name != null && name.strip().matches("[A-Za-z0-9ÄÖÜäöüß _\\-]{1,24}");
  }

  public String boardText(Course c) {
    StringBuilder b = new StringBuilder("<gold><b>🏃 Parkour: ").append(Text.esc(c.name)).append("</b></gold>\n<gray>Bestzeiten</gray>");
    int rank = 1;
    for (Map.Entry<String, Best> e : c.top(10)) {
      String color = rank == 1 ? "yellow" : rank == 2 ? "white" : rank == 3 ? "gold" : "gray";
      b.append("\n<").append(color).append('>').append(rank).append(". ").append(Text.esc(e.getValue().name()))
          .append("</").append(color).append("> <dark_gray>–</dark_gray> <aqua>").append(time(e.getValue().ms()))
          .append("</aqua>");
      rank++;
    }
    if (c.records.isEmpty()) {
      b.append("\n<dark_gray>noch niemand im Ziel – sei der Erste!</dark_gray>");
    }
    if (!c.enabled) {
      b.append("\n<red>(gerade geschlossen)</red>");
    }
    return b.toString();
  }

  private static String pointText(Course c, Point p) {
    String closed = c.enabled ? "" : "\n<red>(geschlossen)</red>";
    return switch (p.kind()) {
      case 'S' -> "<green><b>▶ Start</b></green>\n<white>" + Text.esc(c.name) + "</white>" + closed;
      case 'C' -> "<aqua>Checkpoint " + (p.index() + 1) + "</aqua>";
      default -> "<gold><b>🏁 Ziel</b></gold>\n<white>" + Text.esc(c.name) + "</white>";
    };
  }

  // ================================================================ Laufende Versuche

  public boolean isRunning(Player p) {
    return runs.containsKey(p.getUniqueId());
  }

  public Run run(Player p) {
    return runs.get(p.getUniqueId());
  }

  /** Bei jeder Bewegung (aus LobbyPlugin.onMove). */
  public void onMove(Player p, Location from, Location to) {
    Run run = runs.get(p.getUniqueId());
    if (run != null) {
      Course c = courses.get(run.course);
      if (c == null || !c.enabled) {
        abort(p, "Die Strecke wurde geschlossen.");
        return;
      }
      if (to.getY() < c.effectiveFallY() || to.getBlock().isLiquid()) {
        fall(p, run, c);
        return;
      }
    }
    if (from.getBlockX() == to.getBlockX() && from.getBlockY() == to.getBlockY() && from.getBlockZ() == to.getBlockZ()) {
      return;
    }
    Point pt = points.get(key(to));
    if (pt == null || plugin.isBuilder(p)) {
      return;
    }
    Course c = courses.get(pt.course());
    if (c == null || !c.enabled) {
      if (c != null && pt.kind() == 'S') {
        hint(p, null, "<red>Diese Strecke ist gerade geschlossen.");
      }
      return;
    }
    switch (pt.kind()) {
      case 'S' -> begin(p, c);
      case 'C' -> checkpoint(p, run, c, pt.index());
      default -> finish(p, run, c);
    }
  }

  private void hint(Player p, Run run, String text) {
    long now = System.currentTimeMillis();
    if (run != null) {
      // derselbe Hinweis höchstens alle 2 s (man steht ja oft mehrere Ticks auf der Platte)
      if (text.equals(run.lastHintText) && now - run.lastHint < 2000) {
        return;
      }
      run.lastHint = now;
      run.lastHintText = text;
    }
    p.sendRichMessage(Text.PREFIX + text);
  }

  void begin(Player p, Course c) {
    if (!c.complete()) {
      p.sendRichMessage(Text.PREFIX + "<red>Die Strecke „" + Text.esc(c.name) + "“ ist noch nicht fertig (Ziel fehlt).");
      return;
    }
    long now = System.currentTimeMillis();
    Run old = runs.get(p.getUniqueId());
    boolean restart = old != null && old.course.equals(c.id);
    Run run = new Run(p, c.id, now, c.start);
    runs.put(p.getUniqueId(), run);
    p.setFlying(false);
    p.setAllowFlight(false);
    if (old == null || !restart) {
      giveRunItems(p);
      p.sendRichMessage(Text.PREFIX + "<green>Parkour „<white>" + Text.esc(c.name) + "</white>“ gestartet!</green> <gray>"
          + (c.checkpoints.isEmpty() ? "" : c.checkpoints.size() + " Checkpoints · ")
          + "Uhr läuft. Rechtsklick auf die Gegenstände unten: Checkpoint, Neustart, Aufgeben.");
      Best rec = c.record();
      if (rec != null) {
        p.sendRichMessage(Text.PREFIX + "<gray>Rekord: <yellow>" + time(rec.ms()) + "</yellow> von " + Text.esc(rec.name())
            + bestLine(c, p));
      }
    }
    sound(p, Sound.BLOCK_NOTE_BLOCK_PLING, 1.2f);
  }

  private String bestLine(Course c, Player p) {
    Best mine = c.records.get(p.getUniqueId().toString());
    return mine == null ? "" : " · deine Bestzeit: <aqua>" + time(mine.ms()) + "</aqua>";
  }

  private void checkpoint(Player p, Run run, Course c, int index) {
    if (run == null || !run.course.equals(c.id)) {
      hint(p, run, "<gray>Starte erst am Start von „" + Text.esc(c.name) + "“.");
      return;
    }
    if (index < run.next) {
      return; // schon erreicht
    }
    if (index > run.next) {
      hint(p, run, "<yellow>Du hast Checkpoint " + (run.next + 1) + " ausgelassen – zurück!");
      return;
    }
    run.next = index + 1;
    run.respawn = c.checkpoints.get(index);
    long t = System.currentTimeMillis() - run.startMs;
    p.sendRichMessage(Text.PREFIX + "<aqua>Checkpoint " + (index + 1) + "/" + c.checkpoints.size() + "</aqua> <gray>– "
        + time(t));
    sound(p, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f);
  }

  private void finish(Player p, Run run, Course c) {
    if (run == null || !run.course.equals(c.id)) {
      return;
    }
    if (run.next < c.checkpoints.size()) {
      hint(p, run, "<yellow>Erst alle Checkpoints! Dir fehlt noch Checkpoint " + (run.next + 1) + ".");
      return;
    }
    long ms = System.currentTimeMillis() - run.startMs;
    end(p);
    String uid = p.getUniqueId().toString();
    Best before = c.records.get(uid);
    Best rec = c.record();
    boolean personal = before == null || ms < before.ms();
    boolean courseRecord = rec == null || ms < rec.ms();
    if (personal) {
      c.records.put(uid, new Best(p.getName(), ms, System.currentTimeMillis()));
      save();
      refreshBoard(c);
    }
    p.sendRichMessage(Text.PREFIX + "<gold><b>🏁 Ziel!</b></gold> <white>" + time(ms) + "</white>"
        + (run.fails > 0 ? " <gray>(" + run.fails + "× gestürzt)</gray>" : "")
        + (personal && before != null ? " <green>Neue Bestzeit! (vorher " + time(before.ms()) + ")</green>"
            : personal ? " <green>Erste Bestzeit!</green>" : " <gray>Bestzeit: " + time(before.ms()) + "</gray>"));
    sound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f);
    if (courseRecord) {
      String text = Text.PREFIX + "<gold>🏆 <white>" + Text.esc(p.getName()) + "</white> hat einen neuen Rekord auf „"
          + Text.esc(c.name) + "“ aufgestellt: <yellow>" + time(ms) + "</yellow>"
          + (rec != null ? " <gray>(vorher " + time(rec.ms()) + " von " + Text.esc(rec.name()) + ")</gray>" : "");
      for (Player o : Bukkit.getOnlinePlayers()) {
        o.sendRichMessage(text);
      }
      Map<String, Object> params = new LinkedHashMap<>();
      params.put("course", c.name);
      params.put("ms", ms);
      params.put("record", true);
      plugin.bridge().request(p, "parkour", params, null);
    }
  }

  private void fall(Player p, Run run, Course c) {
    run.fails++;
    Location l = (run.respawn != null ? run.respawn : c.start).toLocation();
    if (l == null) {
      abort(p, "Die Welt der Strecke ist nicht geladen.");
      return;
    }
    teleport(p, l);
    sound(p, Sound.ENTITY_ENDERMAN_TELEPORT, 1.4f);
  }

  /** Zum letzten Checkpoint (Hotbar). */
  void toCheckpoint(Player p) {
    Run run = runs.get(p.getUniqueId());
    Course c = run == null ? null : courses.get(run.course);
    if (c == null) {
      return;
    }
    Location l = (run.respawn != null ? run.respawn : c.start).toLocation();
    if (l != null) {
      teleport(p, l);
    }
  }

  /** Neu starten (Hotbar): zurück zum Start, Uhr läuft beim Betreten der Startplatte neu. */
  void restart(Player p) {
    Run run = runs.get(p.getUniqueId());
    Course c = run == null ? null : courses.get(run.course);
    if (c == null) {
      return;
    }
    Location l = c.start.toLocation();
    if (l != null) {
      teleport(p, l);
      begin(p, c);
    }
  }

  /** Versuch abbrechen (mit Grund) und normale Lobby-Gegenstände zurückgeben. */
  public void abort(Player p, String reason) {
    if (runs.containsKey(p.getUniqueId())) {
      end(p);
      if (reason != null) {
        p.sendRichMessage(Text.PREFIX + "<gray>Parkour beendet: " + reason);
      }
    }
  }

  private void end(Player p) {
    runs.remove(p.getUniqueId());
    plugin.restoreItems(p);
  }

  public void forget(UUID id) {
    runs.remove(id);
    ownTeleport.remove(id);
  }

  /** Teleport von außen (Portal, /warp, Void …) beendet den Versuch. */
  public void onTeleport(Player p) {
    if (!ownTeleport.contains(p.getUniqueId()) && isRunning(p)) {
      plugin.later(() -> abort(p, "du hast dich wegteleportiert."), 1L);
    }
  }

  private void teleport(Player p, Location l) {
    ownTeleport.add(p.getUniqueId());
    try {
      p.setFallDistance(0f);
      p.setVelocity(new Vector(0, 0, 0));
      p.teleport(l);
    } finally {
      ownTeleport.remove(p.getUniqueId());
    }
  }

  /** Teleport zum Start einer Strecke (Menü). */
  public void teleportToStart(Player p, Course c) {
    Location l = c.start == null ? null : c.start.toLocation();
    if (l == null) {
      p.sendRichMessage(Text.PREFIX + "<red>Die Strecke hat noch keinen Start.");
      return;
    }
    abort(p, null);
    teleport(p, l);
  }

  /** Rechtsklick mit einem Parkour-Gegenstand. true = behandelt. */
  public boolean onItem(Player p, Material m) {
    if (!isRunning(p)) {
      return false;
    }
    if (m == ITEM_CHECKPOINT) {
      toCheckpoint(p);
    } else if (m == ITEM_RESTART) {
      restart(p);
    } else if (m == ITEM_QUIT) {
      abort(p, "aufgegeben.");
    } else {
      return false;
    }
    return true;
  }

  private void giveRunItems(Player p) {
    PlayerInventory inv = p.getInventory();
    inv.setItem(SLOT_CHECKPOINT, Text.item(ITEM_CHECKPOINT, "<aqua><b>Zum Checkpoint", "Rechtsklick: zurück zum letzten Checkpoint"));
    inv.setItem(SLOT_RESTART, Text.item(ITEM_RESTART, "<yellow><b>Neu starten", "Rechtsklick: zurück zum Start"));
    inv.setItem(SLOT_QUIT, Text.item(ITEM_QUIT, "<red><b>Aufgeben", "Rechtsklick: Parkour beenden"));
  }

  private static void sound(Player p, Sound s, float pitch) {
    try {
      p.playSound(p.getLocation(), s, 0.8f, pitch);
    } catch (RuntimeException ignored) {
      // Sound ist Deko
    }
  }

  /** Uhr in der Aktionsleiste (alle 2 Ticks). */
  private void showTimers() {
    long now = System.currentTimeMillis();
    for (Run run : runs.values()) {
      Course c = courses.get(run.course);
      if (c == null || !run.player.isOnline()) {
        continue;
      }
      run.player.sendActionBar(Text.mm("<gold>⏱ " + time(now - run.startMs) + "</gold>"
          + (c.checkpoints.isEmpty() ? "" : " <gray>· Checkpoint " + run.next + "/" + c.checkpoints.size() + "</gray>")
          + (run.fails > 0 ? " <dark_gray>· ✖ " + run.fails + "</dark_gray>" : "")));
    }
  }

  // ================================================================ Hologramme

  private void maintain() {
    for (Course c : courses.values()) {
      if (c.start != null) {
        ensureHolo("ps:" + c.id, c.start, 1.3, pointText(c, new Point(c.id, 'S', 0)));
      }
      for (int i = 0; i < c.checkpoints.size(); i++) {
        ensureHolo("pc:" + c.id + ":" + i, c.checkpoints.get(i), 1.1, pointText(c, new Point(c.id, 'C', i)));
      }
      if (c.finish != null) {
        ensureHolo("pf:" + c.id, c.finish, 1.3, pointText(c, new Point(c.id, 'F', 0)));
      }
      if (c.board != null) {
        ensureHolo("pb:" + c.id, c.board, 0, boardText(c));
      }
    }
  }

  private void ensureHolo(String key, Loc at, double up, String text) {
    Location l = at.toLocation();
    if (l == null || !l.isChunkLoaded()) {
      return;
    }
    TextDisplay d = holos.get(key);
    if (d == null || !d.isValid()) {
      Location pos = new Location(l.getWorld(), Math.floor(l.getX()) + 0.5, l.getY() + up, Math.floor(l.getZ()) + 0.5, 0f, 0f);
      d = l.getWorld().spawn(pos, TextDisplay.class, e -> {
        e.setPersistent(false);
        e.addScoreboardTag(WorldObjects.TAG);
        e.setBillboard(Display.Billboard.CENTER);
      });
      holos.put(key, d);
    }
    d.text(Text.mm(text));
  }

  private void refreshBoard(Course c) {
    TextDisplay d = holos.get("pb:" + c.id);
    if (d != null && d.isValid()) {
      d.text(Text.mm(boardText(c)));
    }
  }

  /** Alle Hologramme neu aufbauen (nach Änderungen an Strecken). */
  void rebuild() {
    for (TextDisplay d : holos.values()) {
      d.remove();
    }
    holos.clear();
    maintain();
  }

  // ================================================================ Einrichten (Admin-Menü)

  private void reindex() {
    points.clear();
    for (Course c : courses.values()) {
      if (c.start != null) {
        points.put(key(c.start), new Point(c.id, 'S', 0));
      }
      for (int i = 0; i < c.checkpoints.size(); i++) {
        points.put(key(c.checkpoints.get(i)), new Point(c.id, 'C', i));
      }
      if (c.finish != null) {
        points.put(key(c.finish), new Point(c.id, 'F', 0));
      }
    }
  }

  /** Punkt auf dem Block, in dem die Füße stehen; Mitte des Blocks, Blickrichtung des Spielers. */
  private static Loc pointAt(Location l) {
    return new Loc(l.getWorld().getName(), Math.floor(l.getX()) + 0.5, Math.floor(l.getY()), Math.floor(l.getZ()) + 0.5,
        l.getYaw(), 0f);
  }

  /** Prüft, ob hier schon ein anderer Punkt liegt. */
  private void checkFree(Loc at, Point self) {
    Point there = points.get(key(at));
    if (there != null && !there.equals(self)) {
      Course c = courses.get(there.course());
      throw new IllegalArgumentException("Hier liegt schon " + (there.kind() == 'S' ? "der Start" : there.kind() == 'F'
          ? "das Ziel" : "Checkpoint " + (there.index() + 1)) + " von „" + (c == null ? "?" : c.name) + "“.");
    }
  }

  /** Setzt eine Druckplatte, wenn der Block frei ist; true = gesetzt oder schon da. */
  private static boolean placePlate(Location l, Material plate) {
    Block b = l.getBlock();
    if (b.getType() == plate) {
      return true;
    }
    if (b.isEmpty()) {
      b.setType(plate, false);
      return true;
    }
    return false;
  }

  private static void removePlate(Loc at) {
    Location l = at == null ? null : at.toLocation();
    if (l == null) {
      return;
    }
    Block b = l.getBlock();
    if (b.getType() == START_PLATE || b.getType() == CHECKPOINT_PLATE || b.getType() == FINISH_PLATE) {
      b.setType(Material.AIR, false);
    }
  }

  private String placed(Location l, Material plate) {
    return placePlate(l, plate) ? "" : " <yellow>(kein Platz für eine Druckplatte – der Punkt zählt trotzdem)</yellow>";
  }

  public Course create(String name, Location at) {
    if (!validName(name)) {
      throw new IllegalArgumentException("Name: Buchstaben, Zahlen, Leerzeichen, - und _, max. 24 Zeichen.");
    }
    String id = idOf(name);
    if (courses.containsKey(id)) {
      throw new IllegalArgumentException("Eine Strecke „" + name.strip() + "“ gibt es schon.");
    }
    Loc start = pointAt(at);
    checkFree(start, null);
    Course c = new Course();
    c.id = id;
    c.name = name.strip();
    c.start = start;
    courses.put(id, c);
    placePlate(at, START_PLATE);
    changed();
    return c;
  }

  public String setStart(Course c, Location at) {
    Loc l = pointAt(at);
    checkFree(l, new Point(c.id, 'S', 0));
    if (c.start != null && !key(c.start).equals(key(l))) {
      removePlate(c.start);
    }
    c.start = l;
    String extra = placed(at, START_PLATE);
    changed();
    return "Start gesetzt." + extra;
  }

  public String addCheckpoint(Course c, Location at) {
    Loc l = pointAt(at);
    checkFree(l, null);
    c.checkpoints.add(l);
    String extra = placed(at, CHECKPOINT_PLATE);
    changed();
    return "Checkpoint " + c.checkpoints.size() + " gesetzt." + extra;
  }

  public String removeLastCheckpoint(Course c) {
    if (c.checkpoints.isEmpty()) {
      throw new IllegalArgumentException("Die Strecke hat keine Checkpoints.");
    }
    Loc l = c.checkpoints.remove(c.checkpoints.size() - 1);
    removePlate(l);
    changed();
    return "Checkpoint " + (c.checkpoints.size() + 1) + " entfernt.";
  }

  public String setFinish(Course c, Location at) {
    Loc l = pointAt(at);
    checkFree(l, new Point(c.id, 'F', 0));
    if (c.finish != null && !key(c.finish).equals(key(l))) {
      removePlate(c.finish);
    }
    c.finish = l;
    String extra = placed(at, FINISH_PLATE);
    changed();
    return "Ziel gesetzt." + extra;
  }

  public void setBoard(Course c, Location at) {
    c.board = Loc.of(at.clone().add(0, 2.2, 0));
    changed();
  }

  public void removeBoard(Course c) {
    c.board = null;
    changed();
  }

  /** y = null: automatisch (4 Blöcke unter dem tiefsten Punkt). */
  public void setFallY(Course c, Double y) {
    c.fallY = y;
    changed();
  }

  public void setEnabled(Course c, boolean on) {
    c.enabled = on;
    if (!on) {
      for (Run r : new ArrayList<>(runs.values())) {
        if (r.course.equals(c.id)) {
          abort(r.player, "die Strecke wurde geschlossen.");
        }
      }
    }
    changed();
  }

  public void resetRecords(Course c) {
    c.records.clear();
    changed();
  }

  public void delete(Course c) {
    for (Run r : new ArrayList<>(runs.values())) {
      if (r.course.equals(c.id)) {
        abort(r.player, "die Strecke wurde gelöscht.");
      }
    }
    for (Loc l : c.points()) {
      removePlate(l);
    }
    courses.remove(c.id);
    changed();
  }

  private void changed() {
    reindex();
    save();
    rebuild();
  }

  // ================================================================ Speichern

  private void load() {
    if (!file.exists()) {
      return;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8)));
      for (Object o : Json.arr(root.get("courses"))) {
        Map<String, Object> m = Json.obj(o);
        Course c = new Course();
        c.id = String.valueOf(m.get("id"));
        c.name = String.valueOf(m.getOrDefault("name", c.id));
        c.enabled = !Boolean.FALSE.equals(m.get("enabled"));
        c.start = m.get("start") == null ? null : Loc.fromJson(m.get("start"));
        for (Object cp : Json.arr(m.get("checkpoints"))) {
          c.checkpoints.add(Loc.fromJson(cp));
        }
        c.finish = m.get("finish") == null ? null : Loc.fromJson(m.get("finish"));
        c.board = m.get("board") == null ? null : Loc.fromJson(m.get("board"));
        c.fallY = m.get("fallY") instanceof Number n ? n.doubleValue() : null;
        for (Map.Entry<String, Object> e : Json.obj(m.get("records")).entrySet()) {
          Map<String, Object> r = Json.obj(e.getValue());
          long ms = r.get("ms") instanceof Number n ? n.longValue() : 0;
          long at = r.get("at") instanceof Number n ? n.longValue() : 0;
          if (ms > 0) {
            c.records.put(e.getKey(), new Best(String.valueOf(r.get("name")), ms, at));
          }
        }
        courses.put(c.id, c);
      }
    } catch (IOException | RuntimeException e) {
      log.warning("parkour.json nicht lesbar: " + e.getMessage());
    }
  }

  void save() {
    List<Object> list = new ArrayList<>();
    for (Course c : courses.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", c.id);
      m.put("name", c.name);
      m.put("enabled", c.enabled);
      if (c.start != null) {
        m.put("start", c.start.toJson());
      }
      List<Object> cps = new ArrayList<>();
      for (Loc l : c.checkpoints) {
        cps.add(l.toJson());
      }
      m.put("checkpoints", cps);
      if (c.finish != null) {
        m.put("finish", c.finish.toJson());
      }
      if (c.board != null) {
        m.put("board", c.board.toJson());
      }
      if (c.fallY != null) {
        m.put("fallY", c.fallY);
      }
      Map<String, Object> rec = new LinkedHashMap<>();
      for (Map.Entry<String, Best> e : c.records.entrySet()) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("name", e.getValue().name());
        r.put("ms", e.getValue().ms());
        r.put("at", e.getValue().at());
        rec.put(e.getKey(), r);
      }
      m.put("records", rec);
      list.add(m);
    }
    try {
      Files.createDirectories(file.getParentFile().toPath());
      Files.writeString(file.toPath(), Json.write(Map.of("courses", list)), StandardCharsets.UTF_8);
    } catch (IOException e) {
      log.warning("parkour.json nicht speicherbar: " + e.getMessage());
    }
  }
}
