package com.velocitypowered.api.proxy;
public interface ServerConnection extends com.velocitypowered.api.proxy.messages.ChannelMessageSource, com.velocitypowered.api.proxy.messages.ChannelMessageSink {
  com.velocitypowered.api.proxy.server.ServerInfo getServerInfo(); Player getPlayer();
}
