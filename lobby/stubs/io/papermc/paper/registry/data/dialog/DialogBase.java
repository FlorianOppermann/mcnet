package io.papermc.paper.registry.data.dialog;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
public interface DialogBase {
  static Builder builder(net.kyori.adventure.text.Component title) { throw new UnsupportedOperationException(); }
  interface Builder { Builder inputs(java.util.List<? extends DialogInput> inputs); DialogBase build(); }
}
