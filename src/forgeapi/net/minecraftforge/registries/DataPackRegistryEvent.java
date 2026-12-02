package net.minecraftforge.registries;

import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public class DataPackRegistryEvent {
    public static class NewRegistry {
        public static final EventBus BUS = EmptyEventBus.INSTANCE;

        public NewRegistry() {
        }
    }
}
