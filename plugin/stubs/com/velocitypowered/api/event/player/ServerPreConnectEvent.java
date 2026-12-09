package com.velocitypowered.api.event.player;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
public final class ServerPreConnectEvent {
  public Player getPlayer() { throw new UnsupportedOperationException(); }
  public ServerResult getResult() { throw new UnsupportedOperationException(); }
  public void setResult(ServerResult result) { throw new UnsupportedOperationException(); }
  public RegisteredServer getOriginalServer() { throw new UnsupportedOperationException(); }
  public RegisteredServer getPreviousServer() { throw new UnsupportedOperationException(); }
  public static class ServerResult {
    public boolean isAllowed() { throw new UnsupportedOperationException(); }
    public static ServerResult denied() { throw new UnsupportedOperationException(); }
    public static ServerResult allowed(RegisteredServer server) { throw new UnsupportedOperationException(); }
  }
}
