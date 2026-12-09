package io.papermc.paper.registry.data.dialog.action;
public interface DialogAction {
  static CustomClickAction customClick(DialogActionCallback callback, net.kyori.adventure.text.event.ClickCallback.Options options) { throw new UnsupportedOperationException(); }
  interface CustomClickAction extends DialogAction {}
}
