package net.neoforged.fml.javafmlmod;

import net.neoforged.bus.api.EventBus;
import net.neoforged.bus.api.IEventBus;

public final class FMLJavaModLoadingContext {
    private static final FMLJavaModLoadingContext INSTANCE = new FMLJavaModLoadingContext();

    private FMLJavaModLoadingContext() {
    }

    public static FMLJavaModLoadingContext get() {
        return INSTANCE;
    }

    public IEventBus getModEventBus() {
        return EventBus.INSTANCE;
    }
}
