package io.papermc.paper.registry.data.dialog;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
public interface ActionButton {
  static Builder builder(net.kyori.adventure.text.Component label) { throw new UnsupportedOperationException(); }
  interface Builder { Builder action(DialogAction action); ActionButton build(); }
}
