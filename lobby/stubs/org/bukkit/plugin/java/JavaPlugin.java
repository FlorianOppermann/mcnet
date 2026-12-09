package org.bukkit.plugin.java;
public abstract class JavaPlugin extends org.bukkit.plugin.PluginBase {
  public void onEnable() {}
  public final java.io.File getDataFolder() { throw new UnsupportedOperationException(); }
  public java.util.logging.Logger getLogger() { throw new UnsupportedOperationException(); }
  public org.bukkit.command.PluginCommand getCommand(String name) { throw new UnsupportedOperationException(); }
}
