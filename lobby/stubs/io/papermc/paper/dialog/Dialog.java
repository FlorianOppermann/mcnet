package io.papermc.paper.dialog;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry;
public interface Dialog extends net.kyori.adventure.dialog.DialogLike {
  static Dialog create(java.util.function.Consumer<RegistryBuilderFactory<Dialog, ? extends DialogRegistryEntry.Builder>> value) { throw new UnsupportedOperationException(); }
}
