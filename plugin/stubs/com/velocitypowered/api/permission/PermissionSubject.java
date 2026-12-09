package com.velocitypowered.api.permission;
public interface PermissionSubject {
  default boolean hasPermission(String permission) { return false; }
  Tristate getPermissionValue(String permission);
}
