package io.papermc.paper.event.player;
public abstract class AbstractChatEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
  public final boolean isCancelled() { throw new UnsupportedOperationException(); }
  public final void setCancelled(boolean cancel) { throw new UnsupportedOperationException(); }
}
