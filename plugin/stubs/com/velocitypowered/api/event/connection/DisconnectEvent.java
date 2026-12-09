package com.velocitypowered.api.event.connection;
import com.velocitypowered.api.proxy.Player;
public final class DisconnectEvent {
  private final Player player;
  public DisconnectEvent(Player player, LoginStatus status) { this.player = player; }
  public Player getPlayer() { return player; }
  public enum LoginStatus { SUCCESSFUL_LOGIN, CONFLICTING_LOGIN, CANCELLED_BY_USER, CANCELLED_BY_PROXY, CANCELLED_BY_USER_BEFORE_COMPLETE, PRE_SERVER_JOIN }
}
