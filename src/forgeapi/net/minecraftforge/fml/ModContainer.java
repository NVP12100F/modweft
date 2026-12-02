package net.minecraftforge.fml;

import net.minecraftforge.fml.config.ModConfig;

public class ModContainer {
    public static final ModContainer INSTANCE = new ModContainer();

    public String getModId() {
        return System.getProperty("mcbridge.currentMod", "mcbridge");
    }

    public void addConfig(ModConfig config) {
    }
}
