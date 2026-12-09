package net.kyori.adventure.audience;
public interface Audience { default void sendPlayerListHeaderAndFooter(net.kyori.adventure.text.Component header, net.kyori.adventure.text.Component footer) { throw new UnsupportedOperationException(); }
  default void sendActionBar(net.kyori.adventure.text.Component message) { throw new UnsupportedOperationException(); }
  default void showDialog(net.kyori.adventure.dialog.DialogLike dialog) { throw new UnsupportedOperationException(); } }
