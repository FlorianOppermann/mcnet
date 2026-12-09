package io.papermc.paper.registry.data.dialog;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.type.DialogType;
public interface DialogRegistryEntry {
  interface Builder extends DialogRegistryEntry, io.papermc.paper.registry.RegistryBuilder<Dialog> {
    Builder base(DialogBase dialogBase);
    Builder type(DialogType dialogType);
  }
}
