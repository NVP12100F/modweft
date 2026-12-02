package net.minecraftforge.fml.event.lifecycle;

import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public class FMLDedicatedServerSetupEvent {
    public FMLDedicatedServerSetupEvent() {
    }

    public static EventBus getBus(BusGroup group) {
        return EmptyEventBus.INSTANCE;
    }
}
