package net.minecraftforge.fml.config;

import net.minecraftforge.fml.ModContainer;

public final class ModConfig {
    public enum Type {
        COMMON, CLIENT, SERVER
    }

    public ModConfig(Type type, IConfigSpec spec, ModContainer container, String fileName) {
    }

    public Type getType() {
        return Type.COMMON;
    }

    public IConfigSpec getSpec() {
        return null;
    }
}
