package com.velocitypowered.api.event.player;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Optional;
public final class ServerConnectedEvent {
  private final Player player; private final RegisteredServer server; private final RegisteredServer previous;
  public ServerConnectedEvent(Player player, RegisteredServer server, RegisteredServer previous) { this.player = player; this.server = server; this.previous = previous; }
  public Player getPlayer() { return player; }
  public RegisteredServer getServer() { return server; }
  public Optional<RegisteredServer> getPreviousServer() { return Optional.ofNullable(previous); }
}
