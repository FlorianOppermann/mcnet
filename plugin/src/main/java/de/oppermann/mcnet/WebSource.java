package de.oppermann.mcnet;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import java.util.function.Consumer;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/**
 * Befehlsquelle für das Web-Dashboard: /mc-Befehle laufen im Namen des angemeldeten Admins,
 * Rückmeldungen (MiniMessage) gehen in seinen Nachrichten-Feed im Browser.
 */
final class WebSource implements CommandSource {

  private final String name;
  private final Consumer<String> sink;

  WebSource(String name, Consumer<String> sink) {
    this.name = name;
    this.sink = sink;
  }

  String name() {
    return name;
  }

  @Override
  public void sendRichMessage(String message) {
    sink.accept(message);
  }

  @Override
  public void sendRichMessage(String message, TagResolver... resolvers) {
    sink.accept(message);
  }

  @Override
  public void sendPlainMessage(String message) {
    sink.accept(Msg.esc(message));
  }

  @Override
  public Tristate getPermissionValue(String permission) {
    return Tristate.TRUE; // nur Admins kommen überhaupt ins Dashboard
  }
}
