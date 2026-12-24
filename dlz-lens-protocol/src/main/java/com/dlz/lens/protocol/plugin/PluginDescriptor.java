package com.dlz.lens.protocol.plugin;

import lombok.Getter;

import java.util.*;

@Getter
public final class PluginDescriptor {
    private final String id;
    private final Set<String> eventTypes;

    public PluginDescriptor(String id, String... eventTypes) {
        if (id == null || !id.matches("[a-z][a-z0-9.-]{0,63}"))
            throw new IllegalArgumentException("Invalid plugin id");
        this.id = id;
        this.eventTypes =
                Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(eventTypes)));
    }

    public String getName() {
        return id;
    }

}
