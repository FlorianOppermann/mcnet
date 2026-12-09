package com.velocitypowered.api.proxy.server;
import java.net.InetSocketAddress;
public final class ServerInfo {
  private final String name; private final InetSocketAddress address;
  public ServerInfo(String name, InetSocketAddress address) { this.name = name; this.address = address; }
  public final String getName() { return name; }
  public final InetSocketAddress getAddress() { return address; }
  @Override public String toString() { return "ServerInfo{" + name + "=" + address + "}"; }
}
