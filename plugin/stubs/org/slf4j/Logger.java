package org.slf4j;
public interface Logger { void info(String m); void warn(String m); void warn(String m, Throwable t); void error(String m); void error(String m, Throwable t); void debug(String m); }
