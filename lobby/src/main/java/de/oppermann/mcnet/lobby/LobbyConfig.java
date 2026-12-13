package de.oppermann.mcnet.lobby;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Properties;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

/** Lobby-Einstellungen (Spawn, Zeit, Wetter) in plugins/mcnet-lobby/lobby.properties. */
public final class LobbyConfig {

  private final File file;
  private final Logger log;
  private final Properties p = new Properties();

  LobbyConfig(File file, Logger log) {
    this.file = file;
    this.log = log;
    if (file.exists()) {
      try (Reader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
        p.load(r);
      } catch (IOException e) {
        log.warning("lobby.properties nicht lesbar: " + e.getMessage());
      }
    }
  }

  private void save() {
    try {
      Files.createDirectories(file.getParentFile().toPath());
      try (Writer w = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
        p.store(w, "mcnet-lobby");
      }
    } catch (IOException e) {
      log.warning("lobby.properties nicht speicherbar: " + e.getMessage());
    }
  }

  /** Gespeicherter Spawn oder der Welt-Spawn der ersten Welt. */
  Location spawn() {
    String worldName = p.getProperty("spawn.world");
    World w = worldName == null ? null : Bukkit.getWorld(worldName);
    if (w == null) {
      List<World> worlds = Bukkit.getWorlds();
      return worlds.get(0).getSpawnLocation();
    }
    try {
      return new Location(w,
          Double.parseDouble(p.getProperty("spawn.x")),
          Double.parseDouble(p.getProperty("spawn.y")),
          Double.parseDouble(p.getProperty("spawn.z")),
          Float.parseFloat(p.getProperty("spawn.yaw", "0")),
          Float.parseFloat(p.getProperty("spawn.pitch", "0")));
    } catch (RuntimeException e) {
      return w.getSpawnLocation();
    }
  }

  public void setSpawn(Location l) {
    p.setProperty("spawn.world", l.getWorld().getName());
    p.setProperty("spawn.x", Double.toString(l.getX()));
    p.setProperty("spawn.y", Double.toString(l.getY()));
    p.setProperty("spawn.z", Double.toString(l.getZ()));
    p.setProperty("spawn.yaw", Float.toString(l.getYaw()));
    p.setProperty("spawn.pitch", Float.toString(l.getPitch()));
    save();
  }

  /** Festgesetzte Tageszeit in Ticks, -1 = normaler Tag/Nacht-Wechsel. */
  public long timeLock() {
    try {
      return Long.parseLong(p.getProperty("time.lock", "-1"));
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  public void setTimeLock(long ticks) {
    p.setProperty("time.lock", Long.toString(ticks));
    save();
  }

  public boolean clearWeather() {
    return Boolean.parseBoolean(p.getProperty("weather.clear", "false"));
  }

  public void setClearWeather(boolean on) {
    p.setProperty("weather.clear", Boolean.toString(on));
    save();
  }

  boolean doubleJump() {
    return Boolean.parseBoolean(p.getProperty("doublejump", "true"));
  }
}
