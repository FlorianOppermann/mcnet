package com.velocitypowered.api.proxy;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.proxy.server.*;
import com.velocitypowered.api.scheduler.Scheduler;
import java.util.*;
public interface ProxyServer {
  Optional<Player> getPlayer(String username); Optional<Player> getPlayer(java.util.UUID uuid); Collection<Player> getAllPlayers();
  Optional<RegisteredServer> getServer(String name); Collection<RegisteredServer> getAllServers();
  RegisteredServer registerServer(ServerInfo server); void unregisterServer(ServerInfo server);
  CommandManager getCommandManager(); Scheduler getScheduler();
  com.velocitypowered.api.proxy.messages.ChannelRegistrar getChannelRegistrar();
}
