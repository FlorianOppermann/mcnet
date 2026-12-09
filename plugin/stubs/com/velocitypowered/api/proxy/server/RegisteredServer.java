package com.velocitypowered.api.proxy.server;
import com.velocitypowered.api.proxy.Player;
import java.util.Collection; import java.util.concurrent.CompletableFuture;
public interface RegisteredServer { ServerInfo getServerInfo(); Collection<Player> getPlayersConnected(); CompletableFuture<ServerPing> ping(); }
