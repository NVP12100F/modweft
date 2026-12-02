package net.minecraftforge.fml.javafmlmod;

import net.minecraftforge.eventbus.api.bus.BusGroup;
import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.IConfigSpec;
import net.minecraftforge.fml.config.ModConfig;

import java.util.function.Supplier;

/** 最小桩：构造器注入拿到它，getModEventBus() 拿到空的事件总线。 */
public final class FMLJavaModLoadingContext extends ModLoadingContext {
    private static final FMLJavaModLoadingContext INSTANCE = new FMLJavaModLoadingContext();

    private FMLJavaModLoadingContext() {
    }

    public static FMLJavaModLoadingContext get() {
        return INSTANCE;
    }

    public EventBus getModEventBus() {
        return EmptyEventBus.INSTANCE;
    }

    public BusGroup getModBusGroup() {
        return BusGroup.INSTANCE;
    }

    public FMLModContainer getContainer() {
        return FMLModContainer.INSTANCE;
    }

    public <T> void registerExtensionPoint(Class<T> point, Supplier<T> extension) {
    }

    public void registerConfig(ModConfig.Type type, IConfigSpec spec, String fileName) {
    }

    /** 26.3 的社区 Mod 也常用两参重载，文件名由 Mod 自己决定。 */
    public void registerConfig(ModConfig.Type type, IConfigSpec spec) {
    }

    public void registerDisplayTest(Supplier<String> version) {
    }
}
