package de.oppermann.mcnet.admin.ui;

import de.oppermann.mcnet.admin.Lang;
import de.oppermann.mcnet.common.I18n;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Fragt einen Text ab: als Dialog-Fenster (Client ab 1.21.6) und zusätzlich als Befehl zum Anklicken im
 * Chat – so geht es auch mit älteren Clients.
 */
public final class Prompt {

  private Prompt() {
  }

  /** fallbackCommand wird im Chat zum Vervollständigen angeboten (z. B. "/admin head "). */
  public static void ask(Plugin plugin, Player p, String title, String label, String initial, String fallbackCommand,
      Consumer<String> onValue) {
    p.sendRichMessage(Text.PREFIX + I18n.tr("prompt.chat", "title", title, "cmd", fallbackCommand));
    try {
      String lang = Lang.of(p);
      DialogAction submit = DialogAction.customClick((view, audience) -> {
        String v = view.getText("value");
        if (v != null && !v.isBlank()) {
          Bukkit.getScheduler().runTask(plugin, () -> I18n.run(lang, () -> onValue.accept(v.strip())));
        }
      }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build());
      DialogInput input = DialogInput.text("value", Text.mm(label)).width(240).initial(initial == null ? "" : initial)
          .maxLength(256).build();
      Dialog dialog = Dialog.create(b -> b.empty()
          .base(DialogBase.builder(Text.mm("<gold>" + title)).inputs(List.of(input)).build())
          .type(DialogType.confirmation(
              ActionButton.builder(Text.mm("<green>OK")).action(submit).build(),
              ActionButton.builder(Text.mm(I18n.tr("prompt.cancel"))).build())));
      p.closeInventory();
      p.showDialog(dialog);
    } catch (RuntimeException | LinkageError e) {
      // Server ohne Dialog-API: der Chat-Weg reicht
      p.closeInventory();
    }
  }
}
