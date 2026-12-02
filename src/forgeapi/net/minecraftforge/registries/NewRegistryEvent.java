package net.minecraftforge.registries;

import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public class NewRegistryEvent {
    public static final EventBus BUS = EmptyEventBus.INSTANCE;

    public NewRegistryEvent() {
    }
}
