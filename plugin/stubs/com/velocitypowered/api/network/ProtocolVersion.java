package com.velocitypowered.api.network;
public enum ProtocolVersion { UNKNOWN, MAXIMUM_VERSION; public int getProtocol() { return this == MAXIMUM_VERSION ? 9999 : -1; } }
