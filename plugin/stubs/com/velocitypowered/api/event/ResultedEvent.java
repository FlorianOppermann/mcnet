package com.velocitypowered.api.event;
public interface ResultedEvent<R extends ResultedEvent.Result> {
  interface Result { boolean isAllowed(); }
  final class ComponentResult implements Result {
    public boolean isAllowed() { throw new UnsupportedOperationException(); }
    public static ComponentResult allowed() { throw new UnsupportedOperationException(); }
    public static ComponentResult denied(net.kyori.adventure.text.Component reason) { throw new UnsupportedOperationException(); }
  }
}
