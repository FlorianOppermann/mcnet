package de.oppermann.mcnet.command;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.Player;
import de.oppermann.mcnet.common.I18n;
import de.oppermann.mcnet.i18n.Languages;
import de.oppermann.mcnet.lobby.LobbyBridge;
import de.oppermann.mcnet.util.Msg;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** /lang [sprache|auto] – Sprache für einen Spieler wählen (sonst gilt die Sprache des Minecraft-Clients). */
public final class LanguageCommand implements SimpleCommand {

  private final Supplier<LobbyBridge> bridge;

  public LanguageCommand(Supplier<LobbyBridge> bridge) {
    this.bridge = bridge;
  }

  @Override
  public void execute(Invocation inv) {
    if (!(inv.source() instanceof Player p)) {
      inv.source().sendRichMessage(Msg.error(I18n.tr("lang.players_only")));
      return;
    }
    String[] a = inv.arguments();
    if (a.length == 0) {
      Languages.run(p, () -> {
        String chosen = Languages.chosen(p);
        p.sendRichMessage(Msg.info(I18n.tr(chosen == null ? "lang.current_auto" : "lang.current_chosen", "lang",
            I18n.lang(), "languages", String.join(", ", I18n.languages()))));
      });
      return;
    }
    String arg = a[0];
    if (arg.equalsIgnoreCase("auto")) {
      Languages.choose(p, null);
    } else {
      String lang = I18n.normalize(arg);
      if (lang == null) {
        Languages.run(p, () -> p.sendRichMessage(Msg.error(I18n.tr("lang.unknown", "lang", Msg.esc(arg), "languages",
            String.join(", ", I18n.languages())))));
        return;
      }
      Languages.choose(p, lang);
    }
    LobbyBridge b = bridge.get();
    if (b != null) {
      b.pushEvent(p, "lang");
    }
    Languages.run(p, () -> p.sendRichMessage(Msg.ok(I18n.tr("lang.changed", "lang", I18n.lang()))));
  }

  @Override
  public List<String> suggest(Invocation inv) {
    List<String> out = new ArrayList<>(I18n.languages());
    out.add("auto");
    String last = inv.arguments().length == 0 ? "" : inv.arguments()[0];
    return CommandSupport.filter(out, last);
  }
}
