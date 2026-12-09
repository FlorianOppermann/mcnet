package io.papermc.paper.registry.data.dialog.input;
import net.kyori.adventure.text.Component;
public interface DialogInput {
  static SingleOptionDialogInput.Builder singleOption(String key, Component label, java.util.List<SingleOptionDialogInput.OptionEntry> entries) { throw new UnsupportedOperationException(); }
  static TextDialogInput.Builder text(String key, Component label) { throw new UnsupportedOperationException(); }
}
