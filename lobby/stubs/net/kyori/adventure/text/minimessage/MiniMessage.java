package net.kyori.adventure.text.minimessage;
public interface MiniMessage {
  static MiniMessage miniMessage() { throw new UnsupportedOperationException(); }
  default net.kyori.adventure.text.Component deserialize(String input, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... r) { throw new UnsupportedOperationException(); }
}
