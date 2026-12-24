package com.dlz.lens.protocol.plugin;

public interface PluginStatusReporter {
    void installed(String adapter);

    void degraded(String adapter);
}
