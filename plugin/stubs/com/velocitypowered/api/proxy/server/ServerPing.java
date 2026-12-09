package com.velocitypowered.api.proxy.server;
public final class ServerPing {
  public Builder asBuilder() { throw new UnsupportedOperationException(); }
  public Version getVersion() { throw new UnsupportedOperationException(); }
  public static final class Builder {
    public Builder description(net.kyori.adventure.text.Component description) { throw new UnsupportedOperationException(); }
    public Builder version(Version version) { throw new UnsupportedOperationException(); }
    public ServerPing build() { throw new UnsupportedOperationException(); }
  }
  public static final class Version {
    public Version(int protocol, String name) { throw new UnsupportedOperationException(); }
    public int getProtocol() { throw new UnsupportedOperationException(); }
    public String getName() { throw new UnsupportedOperationException(); }
  }
}
