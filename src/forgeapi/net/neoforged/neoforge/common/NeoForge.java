package net.neoforged.neoforge.common;

import net.neoforged.bus.api.EventBus;
import net.neoforged.bus.api.IEventBus;

public final class NeoForge {
    public static final IEventBus EVENT_BUS = EventBus.INSTANCE;

    private NeoForge() {
    }
}
