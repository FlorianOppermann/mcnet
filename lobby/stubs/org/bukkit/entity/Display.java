package org.bukkit.entity;
public interface Display extends Entity { void setBillboard(Billboard b); enum Billboard { FIXED, VERTICAL, HORIZONTAL, CENTER } }
