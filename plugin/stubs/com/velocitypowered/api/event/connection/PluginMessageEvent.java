package com.velocitypowered.api.event.connection;
import com.velocitypowered.api.proxy.messages.*;
public final class PluginMessageEvent {
  public ForwardResult getResult() { throw new UnsupportedOperationException(); }
  public void setResult(ForwardResult result) { throw new UnsupportedOperationException(); }
  public ChannelMessageSource getSource() { throw new UnsupportedOperationException(); }
  public ChannelMessageSink getTarget() { throw new UnsupportedOperationException(); }
  public ChannelIdentifier getIdentifier() { throw new UnsupportedOperationException(); }
  public byte[] getData() { throw new UnsupportedOperationException(); }
  public static final class ForwardResult {
    public static ForwardResult forward() { throw new UnsupportedOperationException(); }
    public static ForwardResult handled() { throw new UnsupportedOperationException(); }
  }
}
