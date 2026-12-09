package io.papermc.paper.registry.data.dialog.input;
public interface SingleOptionDialogInput extends DialogInput {
  interface OptionEntry { static OptionEntry create(String id, net.kyori.adventure.text.Component display, boolean initial) { throw new UnsupportedOperationException(); } }
  interface Builder { Builder width(int width); SingleOptionDialogInput build(); }
}
