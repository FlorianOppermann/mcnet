package net.kyori.adventure.text.minimessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
/** Stub – in Tests liefert deserialize eine Komponente, deren toString() der Eingabetext ist. */
public interface MiniMessage {
  static MiniMessage miniMessage() { return new MiniMessage() { }; }
  default Component deserialize(String input, TagResolver... tagResolvers) { return new Component() { @Override public String toString() { return input; } }; }
}
