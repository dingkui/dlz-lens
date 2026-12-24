package com.dlz.lens.protocol.plugin;

/** Restores the previous thread context on close. Use on the same thread as activation. */
public interface ContextScope extends AutoCloseable {
    ContextScope NOOP = () -> {};

    @Override
    void close();
}
