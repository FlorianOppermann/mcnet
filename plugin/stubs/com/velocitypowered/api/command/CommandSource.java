package com.velocitypowered.api.command;
public interface CommandSource extends net.kyori.adventure.audience.Audience, com.velocitypowered.api.permission.PermissionSubject {
  default void sendRichMessage(String message) {}
  default void sendRichMessage(String message, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {}
  default void sendPlainMessage(String message) {}
}
