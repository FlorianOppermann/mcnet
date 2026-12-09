package com.velocitypowered.api.proxy;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import java.util.Optional; import java.util.UUID;
public interface Player extends com.velocitypowered.api.command.CommandSource, InboundConnection {
  String getUsername(); UUID getUniqueId(); Optional<ServerConnection> getCurrentServer();
  ConnectionRequestBuilder createConnectionRequest(RegisteredServer server);
  com.velocitypowered.api.network.ProtocolVersion getProtocolVersion();
  void disconnect(net.kyori.adventure.text.Component reason);
}
