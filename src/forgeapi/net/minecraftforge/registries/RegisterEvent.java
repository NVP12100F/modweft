package net.minecraftforge.registries;

import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public class RegisterEvent {
    public static EventBus getBus(BusGroup group) {
        return EmptyEventBus.INSTANCE;
    }

    public IForgeRegistry getForgeRegistry() {
        return ForgeRegistries.MOB_EFFECTS;
    }
}
