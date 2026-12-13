package de.oppermann.mcnet.web;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.permission.Tristate;
import de.oppermann.mcnet.util.Msg;
import java.util.function.Consumer;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;

/**
 * Befehlsquelle für das Web-Dashboard: /mc-Befehle laufen im Namen des angemeldeten Admins,
 * Rückmeldungen (MiniMessage) gehen in seinen Nachrichten-Feed im Browser.
 */
public final class WebCommandSource implements CommandSource {

  private final String name;
  private final Consumer<String> sink;

  public WebCommandSource(String name, Consumer<String> sink) {
    this.name = name;
    this.sink = sink;
  }

  public String name() {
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
