package net.neoforged.fml;

import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;

public class ModContainer {
    public static final ModContainer INSTANCE = new ModContainer();

    public String getModId() {
        return System.getProperty("mcbridge.currentMod", "mcbridge");
    }

    public net.neoforged.bus.api.IEventBus getEventBus() {
        return net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
    }

    public void registerConfig(ModConfig.Type type, IConfigSpec spec) {
    }

    public void registerExtensionPoint(Class<?> point, IExtensionPoint extension) {
    }

    public Object getModInfo() {
        return null;
    }
}
