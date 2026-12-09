package org.bukkit.command;
public interface CommandSender extends net.kyori.adventure.audience.Audience { String getName(); default void sendRichMessage(String message) { throw new UnsupportedOperationException(); } }
