package de.oppermann.mcnet.state;

import de.oppermann.mcnet.common.Json;
import de.oppermann.mcnet.config.Settings;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;

/**
 * Im Spiel änderbarer Zustand des Netzwerks: Whitelist, zusätzliche Admins,
 * Live-Einstellungen und MOTD. Liegt als JSON im Datenordner des Plugins.
 */
public final class NetworkState {

  record Entry(String name, String uuid) {
  }

  private final Path file;
  private final Logger log;

  private boolean whitelistOn;
  /** key = Name in Kleinbuchstaben. */
  private final Map<String, Entry> whitelist = new LinkedHashMap<>();
  /** key = Name in Kleinbuchstaben, value = Anzeigename. */
  private final Map<String, String> admins = new LinkedHashMap<>();
  private Integer maxRunning;
  private String defaultRam;
  private Integer maxRamMb;
  private Integer idleMinutes;
  private Integer ramReserveMb;
  private String motd;
  /** Netzwerk-Standardsprache (null = aus der Umgebung, MCNET_LANGUAGE). */
  private String language;
  /** Sprache, die ein Spieler mit /lang gewählt hat (UUID → Sprache). */
  private final Map<String, String> playerLanguages = new java.util.TreeMap<>();
  private String address;
  private String discordStatusMessage;
  private final java.util.Set<String> alwaysOn = new java.util.TreeSet<>();
  /** Server mit Live-Karte. */
  private final java.util.Set<String> liveMaps = new java.util.TreeSet<>();
  /** Spieler, die auf der Live-Karte versteckt sind (klein geschrieben). */
  private final java.util.Set<String> mapHidden = new java.util.TreeSet<>();
  /** Einrichtungs-Assistent: erledigte Schritte und ob er ausgeblendet ist. */
  private final java.util.Set<String> setupDone = new java.util.TreeSet<>();
  private boolean setupDismissed;
  /** Zuletzt gesehene echte Minecraft-Version pro Server (für "LATEST"). */
  private final Map<String, String> mcVersions = new java.util.TreeMap<>();
  /** Laufende Chunk-Vorgenerierungen (Server gesperrt, bis sie fertig sind). */
  private final Map<String, Pregen> pregens = new java.util.TreeMap<>();
  private String restartTime;
  /** Backups: Zeitplan ("HH:mm", "6h" oder null = aus), Backup-Knoten, ausgenommene und geänderte Server. */
  private String backupSchedule;
  private String backupNode;
  private long backupLastRun;
  private final java.util.Set<String> backupExcluded = new java.util.TreeSet<>();
  private final java.util.Set<String> backupDirty = new java.util.TreeSet<>();
  /** Plugin-Pakete je Server (eingeschaltet) und die Dateien, die mcnet dafür hingelegt hat. */
  private final Map<String, java.util.Set<String>> serverPacks = new java.util.TreeMap<>();
  private final Map<String, Map<String, String>> packFiles = new java.util.TreeMap<>();

  /** Vorgenerierung: Radius in Blöcken, Weltgrenze setzen, schon gestartet, Fortschritt. */
  public record Pregen(int radius, boolean border, boolean started, double percent, String eta) {
    public Map<String, Object> json() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("radius", radius);
      m.put("border", border);
      m.put("started", started);
      m.put("percent", percent);
      m.put("eta", eta);
      return m;
    }
  }
  /** Discord-User-ID → Minecraft-Name (per /mc link verknüpft). */
  private final Map<String, String> discordLinks = new LinkedHashMap<>();
  /** Server, die nicht am Netzwerk-Chat teilnehmen. */
  private final java.util.Set<String> chatExcluded = new java.util.TreeSet<>();
  /** Server → zuletzt per Discord gemeldete Update-Version. */
  private final Map<String, String> updateNotified = new LinkedHashMap<>();
  /** Spieler, die eigene Server erstellen dürfen (klein → Anzeigename). */
  private final Map<String, String> creators = new LinkedHashMap<>();
  /** Zugang zu Spieler-Servern: Server → (privat?, eingeladene Spieler klein → Anzeigename). */
  private final Map<String, Access> access = new LinkedHashMap<>();
  private Integer playerServers;
  private Integer playerRamMb;
  /** Wartung fürs ganze Netzwerk (oder null). */
  private Maint netMaint;
  /** Wartung einzelner Server. */
  private final Map<String, Maint> serverMaint = new java.util.TreeMap<>();

  /** Wartungsmodus: seit wann, bis wann (0 = bis auf Weiteres), warum, von wem. */
  public record Maint(long since, long until, String reason, String by) {
    boolean expired(long now) {
      return until > 0 && until <= now;
    }

    Map<String, Object> toJson() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("since", since);
      m.put("until", until);
      if (reason != null) {
        m.put("reason", reason);
      }
      m.put("by", by);
      return m;
    }

    static Maint fromJson(Object o) {
      Map<String, Object> m = Json.obj(o);
      return new Maint(m.get("since") instanceof Number n ? n.longValue() : 0,
          m.get("until") instanceof Number n2 ? n2.longValue() : 0, Json.str(m, "reason"), Json.str(m, "by"));
    }
  }

  /** Zugangsliste eines Servers. */
  static final class Access {
    boolean open;
    final Map<String, String> members = new LinkedHashMap<>();
  }

  private NetworkState(Path file, Logger log) {
    this.file = file;
    this.log = log;
  }

  public static NetworkState load(Path file, Logger log) {
    NetworkState s = new NetworkState(file, log);
    if (!Files.exists(file)) {
      return s;
    }
    try {
      Map<String, Object> root = Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8)));
      Map<String, Object> wl = Json.obj(root.get("whitelist"));
      s.whitelistOn = Boolean.TRUE.equals(wl.get("enabled"));
      for (Object o : Json.arr(wl.get("players"))) {
        Map<String, Object> e = Json.obj(o);
        String name = Json.str(e, "name");
        if (name != null) {
          s.whitelist.put(name.toLowerCase(Locale.ROOT), new Entry(name, Json.str(e, "uuid")));
        }
      }
      for (Object o : Json.arr(root.get("admins"))) {
        if (o != null) {
          s.admins.put(o.toString().toLowerCase(Locale.ROOT), o.toString());
        }
      }
      Map<String, Object> st = Json.obj(root.get("settings"));
      s.maxRunning = intOrNull(st.get("maxRunning"));
      s.defaultRam = Json.str(st, "defaultRam");
      s.maxRamMb = intOrNull(st.get("maxRamMb"));
      s.idleMinutes = intOrNull(st.get("idleMinutes"));
      s.ramReserveMb = intOrNull(st.get("ramReserveMb"));
      s.motd = Json.str(root, "motd");
      s.language = Json.str(root, "language");
      Json.obj(root.get("playerLanguages")).forEach((k, v) -> s.playerLanguages.put(k, String.valueOf(v)));
      s.address = Json.str(root, "address");
      s.discordStatusMessage = Json.str(root, "discordStatusMessage");
      for (Object o : Json.arr(root.get("liveMaps"))) {
        s.liveMaps.add(String.valueOf(o));
      }
      Map<String, Object> setup = Json.obj(root.get("setup"));
      for (Object o : Json.arr(setup.get("done"))) {
        s.setupDone.add(String.valueOf(o));
      }
      s.setupDismissed = Boolean.TRUE.equals(setup.get("dismissed"));
      for (Map.Entry<String, Object> e : Json.obj(root.get("mcVersions")).entrySet()) {
        s.mcVersions.put(e.getKey(), String.valueOf(e.getValue()));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("pregen")).entrySet()) {
        Map<String, Object> p = Json.obj(e.getValue());
        Object r = p.get("radius");
        Object pc = p.get("percent");
        s.pregens.put(e.getKey(), new Pregen(r instanceof Number n ? n.intValue() : 1000,
            Boolean.TRUE.equals(p.get("border")), Boolean.TRUE.equals(p.get("started")),
            pc instanceof Number n ? n.doubleValue() : 0, Json.str(p, "eta")));
      }
      for (Object o : Json.arr(root.get("mapHidden"))) {
        s.mapHidden.add(String.valueOf(o));
      }
      for (Object o : Json.arr(root.get("alwaysOn"))) {
        s.alwaysOn.add(String.valueOf(o));
      }
      s.restartTime = Json.str(root, "restartTime");
      Map<String, Object> bk = Json.obj(root.get("backups"));
      s.backupSchedule = Json.str(bk, "schedule");
      s.backupNode = Json.str(bk, "node");
      s.backupLastRun = bk.get("lastRun") instanceof Number n ? n.longValue() : 0;
      for (Object o : Json.arr(bk.get("excluded"))) {
        s.backupExcluded.add(String.valueOf(o));
      }
      for (Object o : Json.arr(bk.get("dirty"))) {
        s.backupDirty.add(String.valueOf(o));
      }
      Map<String, Object> pk = Json.obj(root.get("packs"));
      for (Map.Entry<String, Object> e : Json.obj(pk.get("enabled")).entrySet()) {
        java.util.Set<String> set = new java.util.TreeSet<>();
        for (Object o : Json.arr(e.getValue())) {
          set.add(String.valueOf(o));
        }
        s.serverPacks.put(e.getKey(), set);
      }
      for (Map.Entry<String, Object> e : Json.obj(pk.get("files")).entrySet()) {
        Map<String, String> m = new java.util.TreeMap<>();
        Json.obj(e.getValue()).forEach((k, v) -> m.put(k, String.valueOf(v)));
        s.packFiles.put(e.getKey(), m);
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("discordLinks")).entrySet()) {
        s.discordLinks.put(e.getKey(), String.valueOf(e.getValue()));
      }
      for (Object o : Json.arr(root.get("chatExcluded"))) {
        s.chatExcluded.add(String.valueOf(o));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("updateNotified")).entrySet()) {
        s.updateNotified.put(e.getKey(), String.valueOf(e.getValue()));
      }
      for (Object o : Json.arr(root.get("creators"))) {
        String n = String.valueOf(o);
        s.creators.put(n.toLowerCase(java.util.Locale.ROOT), n);
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("access")).entrySet()) {
        Map<String, Object> a = Json.obj(e.getValue());
        Access ac = new Access();
        ac.open = Boolean.TRUE.equals(a.get("open"));
        for (Object m : Json.arr(a.get("members"))) {
          String n = String.valueOf(m);
          ac.members.put(n.toLowerCase(java.util.Locale.ROOT), n);
        }
        s.access.put(e.getKey(), ac);
      }
      if (root.get("maintenance") != null) {
        s.netMaint = Maint.fromJson(root.get("maintenance"));
      }
      for (Map.Entry<String, Object> e : Json.obj(root.get("serverMaintenance")).entrySet()) {
        s.serverMaint.put(e.getKey(), Maint.fromJson(e.getValue()));
      }
      s.playerServers = intOrNull(st.get("playerServers"));
      s.playerRamMb = intOrNull(st.get("playerRamMb"));
    } catch (IOException | RuntimeException e) {
      log.error("state.json konnte nicht gelesen werden – starte mit leerem Zustand", e);
    }
    return s;
  }

  private static Integer intOrNull(Object o) {
    return o instanceof Number n ? n.intValue() : null;
  }

  private void save() {
    Map<String, Object> root = new LinkedHashMap<>();
    List<Object> players = new ArrayList<>();
    for (Entry e : whitelist.values()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("name", e.name());
      if (e.uuid() != null) {
        m.put("uuid", e.uuid());
      }
      players.add(m);
    }
    Map<String, Object> wl = new LinkedHashMap<>();
    wl.put("enabled", whitelistOn);
    wl.put("players", players);
    root.put("whitelist", wl);
    root.put("admins", new ArrayList<>(admins.values()));
    Map<String, Object> st = new LinkedHashMap<>();
    if (maxRunning != null) {
      st.put("maxRunning", maxRunning);
    }
    if (defaultRam != null) {
      st.put("defaultRam", defaultRam);
    }
    if (maxRamMb != null) {
      st.put("maxRamMb", maxRamMb);
    }
    if (idleMinutes != null) {
      st.put("idleMinutes", idleMinutes);
    }
    if (ramReserveMb != null) {
      st.put("ramReserveMb", ramReserveMb);
    }
    if (playerServers != null) {
      st.put("playerServers", playerServers);
    }
    if (playerRamMb != null) {
      st.put("playerRamMb", playerRamMb);
    }
    root.put("settings", st);
    if (motd != null) {
      root.put("motd", motd);
    }
    if (language != null) {
      root.put("language", language);
    }
    if (!playerLanguages.isEmpty()) {
      root.put("playerLanguages", new java.util.TreeMap<>(playerLanguages));
    }
    if (address != null) {
      root.put("address", address);
    }
    if (discordStatusMessage != null) {
      root.put("discordStatusMessage", discordStatusMessage);
    }
    root.put("chatExcluded", new ArrayList<>(chatExcluded));
    root.put("alwaysOn", new ArrayList<>(alwaysOn));
    root.put("liveMaps", new ArrayList<>(liveMaps));
    root.put("mapHidden", new ArrayList<>(mapHidden));
    root.put("mcVersions", new LinkedHashMap<>(mcVersions));
    Map<String, Object> pg = new LinkedHashMap<>();
    pregens.forEach((k, v) -> pg.put(k, v.json()));
    root.put("pregen", pg);
    Map<String, Object> setup = new LinkedHashMap<>();
    setup.put("done", new ArrayList<>(setupDone));
    setup.put("dismissed", setupDismissed);
    root.put("setup", setup);
    if (restartTime != null) {
      root.put("restartTime", restartTime);
    }
    Map<String, Object> bk = new LinkedHashMap<>();
    if (backupSchedule != null) {
      bk.put("schedule", backupSchedule);
    }
    if (backupNode != null) {
      bk.put("node", backupNode);
    }
    bk.put("lastRun", backupLastRun);
    bk.put("excluded", new ArrayList<>(backupExcluded));
    bk.put("dirty", new ArrayList<>(backupDirty));
    root.put("backups", bk);
    Map<String, Object> pk = new LinkedHashMap<>();
    Map<String, Object> en = new LinkedHashMap<>();
    serverPacks.forEach((k, v) -> en.put(k, new ArrayList<>(v)));
    pk.put("enabled", en);
    pk.put("files", new LinkedHashMap<>(packFiles));
    root.put("packs", pk);
    root.put("discordLinks", new LinkedHashMap<>(discordLinks));
    root.put("updateNotified", new LinkedHashMap<>(updateNotified));
    root.put("creators", new ArrayList<>(creators.values()));
    Map<String, Object> acc = new LinkedHashMap<>();
    for (Map.Entry<String, Access> e : access.entrySet()) {
      acc.put(e.getKey(), Map.of("open", e.getValue().open, "members", new ArrayList<>(e.getValue().members.values())));
    }
    root.put("access", acc);
    if (netMaint != null) {
      root.put("maintenance", netMaint.toJson());
    }
    Map<String, Object> sm = new LinkedHashMap<>();
    for (Map.Entry<String, Maint> e : serverMaint.entrySet()) {
      sm.put(e.getKey(), e.getValue().toJson());
    }
    root.put("serverMaintenance", sm);
    try {
      Files.createDirectories(file.getParent());
      Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
      Files.writeString(tmp, Json.write(root), StandardCharsets.UTF_8);
      Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      log.error("state.json konnte nicht gespeichert werden", e);
    }
  }

  // ---------------------------------------------------------------- whitelist

  public synchronized boolean whitelistOn() {
    return whitelistOn;
  }

  public synchronized void setWhitelistOn(boolean on) {
    whitelistOn = on;
    save();
  }

  public synchronized List<String> whitelistNames() {
    return whitelist.values().stream().map(Entry::name).toList();
  }

  /** true, wenn neu hinzugefügt. */
  public synchronized boolean whitelistAdd(String name) {
    String key = name.toLowerCase(Locale.ROOT);
    if (whitelist.containsKey(key)) {
      return false;
    }
    whitelist.put(key, new Entry(name, null));
    save();
    return true;
  }

  public synchronized boolean whitelistRemove(String name) {
    boolean removed = whitelist.remove(name.toLowerCase(Locale.ROOT)) != null;
    if (removed) {
      save();
    }
    return removed;
  }

  /** Prüft per UUID oder Name und hält Name/UUID aktuell (Namensänderungen). */
  public synchronized boolean isWhitelisted(String name, UUID uuid) {
    String id = uuid.toString();
    String key = name.toLowerCase(Locale.ROOT);
    for (Map.Entry<String, Entry> e : whitelist.entrySet()) {
      if (id.equals(e.getValue().uuid())) {
        if (!e.getKey().equals(key)) { // Name hat sich geändert
          whitelist.remove(e.getKey());
          whitelist.put(key, new Entry(name, id));
          save();
        }
        return true;
      }
    }
    Entry byName = whitelist.get(key);
    if (byName != null && (byName.uuid() == null || byName.uuid().equals(id))) {
      if (byName.uuid() == null) {
        whitelist.put(key, new Entry(name, id));
        save();
      }
      return true;
    }
    return false;
  }

  // ---------------------------------------------------------------- admins

  public synchronized boolean isExtraAdmin(String name) {
    return admins.containsKey(name.toLowerCase(Locale.ROOT));
  }

  public synchronized List<String> extraAdmins() {
    return new ArrayList<>(admins.values());
  }

  public synchronized boolean addAdmin(String name) {
    if (admins.putIfAbsent(name.toLowerCase(Locale.ROOT), name) != null) {
      return false;
    }
    save();
    return true;
  }

  public synchronized boolean removeAdmin(String name) {
    boolean removed = admins.remove(name.toLowerCase(Locale.ROOT)) != null;
    if (removed) {
      save();
    }
    return removed;
  }

  // ---------------------------------------------------------------- settings / motd

  public synchronized Settings applyTo(Settings base) {
    return base.withRuntime(maxRunning, defaultRam, maxRamMb, idleMinutes, ramReserveMb);
  }

  public synchronized void setSettings(Integer maxRunning, String defaultRam, Integer maxRamMb,
      Integer idleMinutes) {
    if (maxRunning != null) {
      this.maxRunning = maxRunning;
    }
    if (defaultRam != null) {
      this.defaultRam = defaultRam;
    }
    if (maxRamMb != null) {
      this.maxRamMb = maxRamMb;
    }
    if (idleMinutes != null) {
      this.idleMinutes = idleMinutes;
    }
    save();
  }

  /** Öffentliche Adresse fürs Direktverbinden, z. B. 203.0.113.10.nip.io:25566 (oder null). */
  public synchronized String address() {
    return address;
  }

  public synchronized void setAddress(String address) {
    this.address = address;
    save();
  }

  public synchronized String discordStatusMessage() {
    return discordStatusMessage;
  }

  public synchronized void setDiscordStatusMessage(String id) {
    this.discordStatusMessage = id;
    save();
  }

  // ---------------------------------------------------------------- Updates

  public synchronized String updateNotified(String server) {
    return updateNotified.get(server);
  }

  public synchronized void setUpdateNotified(String server, String version) {
    updateNotified.put(server, version);
    save();
  }

  // ---------------------------------------------------------------- Spieler-Server

  public synchronized boolean isCreator(String name) {
    return name != null && creators.containsKey(name.toLowerCase(java.util.Locale.ROOT));
  }

  public synchronized boolean addCreator(String name) {
    boolean added = creators.put(name.toLowerCase(java.util.Locale.ROOT), name) == null;
    save();
    return added;
  }

  public synchronized boolean removeCreator(String name) {
    boolean had = creators.remove(name.toLowerCase(java.util.Locale.ROOT)) != null;
    save();
    return had;
  }

  public synchronized List<String> creators() {
    return new ArrayList<>(creators.values());
  }

  public int playerServers() {
    synchronized (this) {
      return playerServers == null ? 1 : playerServers;
    }
  }

  public synchronized int playerRamMb() {
    return playerRamMb == null ? 3072 : playerRamMb;
  }

  public synchronized void setPlayerLimits(Integer servers, Integer ramMb) {
    if (servers != null) {
      playerServers = servers;
    }
    if (ramMb != null) {
      playerRamMb = ramMb;
    }
    save();
  }

  /** Ist der Server privat (nur Besitzer, Eingeladene, Admins)? Nur Spieler-Server haben Einträge. */
  public synchronized boolean isPrivate(String server) {
    Access a = access.get(server);
    return a != null && !a.open;
  }

  public synchronized boolean hasAccessEntry(String server) {
    return access.containsKey(server);
  }

  public synchronized boolean isMember(String server, String player) {
    Access a = access.get(server);
    return a != null && player != null && a.members.containsKey(player.toLowerCase(java.util.Locale.ROOT));
  }

  public synchronized List<String> members(String server) {
    Access a = access.get(server);
    return a == null ? List.of() : new ArrayList<>(a.members.values());
  }

  /** Ist der Spieler irgendwo eingeladen? (Dann darf er trotz Whitelist ins Netzwerk.) */
  public synchronized boolean invitedAnywhere(String player) {
    String k = player.toLowerCase(java.util.Locale.ROOT);
    return access.values().stream().anyMatch(a -> a.members.containsKey(k));
  }

  public synchronized void initAccess(String server) {
    access.computeIfAbsent(server, k -> new Access());
    save();
  }

  public synchronized void setOpen(String server, boolean open) {
    access.computeIfAbsent(server, k -> new Access()).open = open;
    save();
  }

  public synchronized boolean addMember(String server, String player) {
    boolean added = access.computeIfAbsent(server, k -> new Access()).members
        .put(player.toLowerCase(java.util.Locale.ROOT), player) == null;
    save();
    return added;
  }

  public synchronized boolean removeMember(String server, String player) {
    Access a = access.get(server);
    boolean had = a != null && a.members.remove(player.toLowerCase(java.util.Locale.ROOT)) != null;
    save();
    return had;
  }

  public synchronized void forgetServer(String server) {
    boolean changed = access.remove(server) != null;
    changed |= updateNotified.remove(server) != null;
    changed |= alwaysOn.remove(server);
    changed |= liveMaps.remove(server);
    changed |= mcVersions.remove(server) != null;
    changed |= pregens.remove(server) != null;
    changed |= backupExcluded.remove(server);
    changed |= backupDirty.remove(server);
    changed |= serverPacks.remove(server) != null;
    changed |= packFiles.remove(server) != null;
    changed |= serverMaint.remove(server) != null;
    if (changed) {
      save();
    }
  }

  public synchronized boolean isAlwaysOn(String server) {
    return alwaysOn.contains(server);
  }

  public synchronized List<String> alwaysOn() {
    return new ArrayList<>(alwaysOn);
  }

  public synchronized void setAlwaysOn(String server, boolean on) {
    if (on ? alwaysOn.add(server) : alwaysOn.remove(server)) {
      save();
    }
  }

  /** "HH:mm" oder null. */
  public synchronized String restartTime() {
    return restartTime;
  }

  public synchronized void setRestartTime(String t) {
    restartTime = t;
    save();
  }

  // ---------------------------------------------------------------- Plugin-Pakete

  public synchronized java.util.Set<String> serverPacks(String server) {
    return new java.util.TreeSet<>(serverPacks.getOrDefault(server, java.util.Set.of()));
  }

  public synchronized void setServerPacks(String server, java.util.Set<String> packs) {
    if (packs.isEmpty()) {
      serverPacks.remove(server);
    } else {
      serverPacks.put(server, new java.util.TreeSet<>(packs));
    }
    save();
  }

  public synchronized Map<String, String> packFiles(String server) {
    return new java.util.TreeMap<>(packFiles.getOrDefault(server, Map.of()));
  }

  public synchronized void setPackFiles(String server, Map<String, String> files) {
    if (files.isEmpty()) {
      packFiles.remove(server);
    } else {
      packFiles.put(server, new java.util.TreeMap<>(files));
    }
    save();
  }

  // ---------------------------------------------------------------- Backups

  public synchronized String backupSchedule() {
    return backupSchedule;
  }

  public synchronized void setBackupSchedule(String s) {
    backupSchedule = s;
    save();
  }

  /** Knoten, auf dem alle Backups liegen, oder null = dort, wo der Server läuft. */
  public synchronized String backupNode() {
    return backupNode;
  }

  public synchronized void setBackupNode(String n) {
    backupNode = n;
    save();
  }

  public synchronized long backupLastRun() {
    return backupLastRun;
  }

  public synchronized void setBackupLastRun(long t) {
    backupLastRun = t;
    save();
  }

  public synchronized boolean backupExcluded(String server) {
    return backupExcluded.contains(server);
  }

  public synchronized java.util.Set<String> backupExcludedAll() {
    return new java.util.TreeSet<>(backupExcluded);
  }

  public synchronized void setBackupExcluded(String server, boolean excluded) {
    if (excluded ? backupExcluded.add(server) : backupExcluded.remove(server)) {
      save();
    }
  }

  /** Server, die seit ihrem letzten Backup liefen (nur die sichert der Zeitplan). */
  public synchronized java.util.Set<String> backupDirty() {
    return new java.util.TreeSet<>(backupDirty);
  }

  public synchronized void setBackupDirty(String server, boolean dirty) {
    if (dirty ? backupDirty.add(server) : backupDirty.remove(server)) {
      save();
    }
  }

  public synchronized String linkedMinecraftName(String discordId) {
    return discordLinks.get(discordId);
  }

  public synchronized void link(String discordId, String mcName) {
    discordLinks.put(discordId, mcName);
    save();
  }

  public synchronized boolean unlink(String discordId) {
    boolean r = discordLinks.remove(discordId) != null;
    if (r) {
      save();
    }
    return r;
  }

  public synchronized boolean isChatExcluded(String server) {
    return chatExcluded.contains(server);
  }

  public synchronized List<String> chatExcluded() {
    return new ArrayList<>(chatExcluded);
  }

  public synchronized void setChatExcluded(String server, boolean excluded) {
    if (excluded ? chatExcluded.add(server) : chatExcluded.remove(server)) {
      save();
    }
  }

  public synchronized void setRamReserve(int mb) {
    this.ramReserveMb = mb;
    save();
  }

  public synchronized String motd() {
    return motd;
  }

  public synchronized void setMotd(String motd) {
    this.motd = motd;
    save();
  }

  // ---------------------------------------------------------------- Sprache

  public synchronized String language() {
    return language;
  }

  public synchronized void setLanguage(String language) {
    this.language = language;
    save();
  }

  /** Mit /lang gewählte Sprache, null = automatisch (Client-Sprache). */
  public synchronized String playerLanguage(UUID player) {
    return playerLanguages.get(player.toString());
  }

  public synchronized void setPlayerLanguage(UUID player, String language) {
    if (language == null) {
      playerLanguages.remove(player.toString());
    } else {
      playerLanguages.put(player.toString(), language);
    }
    save();
  }

  // ---------------------------------------------------------------- Wartung

  /** Aktive Wartung: server = null fürs ganze Netzwerk. Abgelaufene zählen nicht. */
  public synchronized Maint maintenance(String server) {
    Maint m = server == null ? netMaint : serverMaint.get(server);
    return m == null || m.expired(System.currentTimeMillis()) ? null : m;
  }

  public synchronized Map<String, Maint> serverMaintenance() {
    long now = System.currentTimeMillis();
    Map<String, Maint> out = new LinkedHashMap<>();
    for (Map.Entry<String, Maint> e : serverMaint.entrySet()) {
      if (!e.getValue().expired(now)) {
        out.put(e.getKey(), e.getValue());
      }
    }
    return out;
  }

  /** m = null schaltet die Wartung aus. Liefert die vorherige (oder null). */
  public synchronized Maint setMaintenance(String server, Maint m) {
    Maint old;
    if (server == null) {
      old = netMaint;
      netMaint = m;
    } else {
      old = m == null ? serverMaint.remove(server) : serverMaint.put(server, m);
    }
    save();
    return old;
  }

  /** Abgelaufene Wartungen entfernen; liefert die betroffenen Bereiche ("" = Netzwerk). */
  public synchronized List<String> expireMaintenance(long now) {
    List<String> ended = new ArrayList<>();
    if (netMaint != null && netMaint.expired(now)) {
      netMaint = null;
      ended.add("");
    }
    for (java.util.Iterator<Map.Entry<String, Maint>> it = serverMaint.entrySet().iterator(); it.hasNext(); ) {
      Map.Entry<String, Maint> e = it.next();
      if (e.getValue().expired(now)) {
        ended.add(e.getKey());
        it.remove();
      }
    }
    if (!ended.isEmpty()) {
      save();
    }
    return ended;
  }

  // ---------------------------------------------------------------- Einrichtung

  public synchronized java.util.Set<String> setupDone() {
    return new java.util.TreeSet<>(setupDone);
  }

  public synchronized void setSetupDone(String step, boolean done) {
    if (done ? setupDone.add(step) : setupDone.remove(step)) {
      save();
    }
  }

  public synchronized boolean setupDismissed() {
    return setupDismissed;
  }

  public synchronized void setSetupDismissed(boolean dismissed) {
    if (setupDismissed != dismissed) {
      setupDismissed = dismissed;
      save();
    }
  }

  public synchronized void resetSetup() {
    setupDone.clear();
    setupDismissed = false;
    save();
  }

  // ---------------------------------------------------------------- Minecraft-Version

  public synchronized String mcVersion(String server) {
    return mcVersions.get(server);
  }

  public synchronized void setMcVersion(String server, String version) {
    if (version != null && !version.equals(mcVersions.get(server))) {
      mcVersions.put(server, version);
      save();
    }
  }

  // ---------------------------------------------------------------- Vorgenerierung

  public synchronized Pregen pregen(String server) {
    return pregens.get(server);
  }

  public synchronized void setPregen(String server, Pregen p) {
    if (p == null) {
      if (pregens.remove(server) != null) {
        save();
      }
      return;
    }
    Pregen old = pregens.put(server, p);
    // Fortschritt nur grob speichern, damit nicht alle 30 s geschrieben wird
    if (old == null || old.started() != p.started() || Math.abs(old.percent() - p.percent()) >= 5) {
      save();
    }
  }

  // ---------------------------------------------------------------- Live-Karte

  public synchronized boolean hasLiveMap(String server) {
    return liveMaps.contains(server);
  }

  public synchronized List<String> liveMaps() {
    return new ArrayList<>(liveMaps);
  }

  /** true, wenn sich etwas geändert hat. */
  public synchronized boolean setLiveMap(String server, boolean on) {
    boolean changed = on ? liveMaps.add(server) : liveMaps.remove(server);
    if (changed) {
      save();
    }
    return changed;
  }

  public synchronized boolean mapHidden(String player) {
    return mapHidden.contains(player.toLowerCase(java.util.Locale.ROOT));
  }

  public synchronized void setMapHidden(String player, boolean hidden) {
    String k = player.toLowerCase(java.util.Locale.ROOT);
    if (hidden ? mapHidden.add(k) : mapHidden.remove(k)) {
      save();
    }
  }
}
