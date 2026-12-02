package net.neoforged.neoforge.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModContainer;

public class ConfigurationScreen extends Screen {
    public ConfigurationScreen(ModContainer container, Screen parent) {
        super(Component.translatable("mcbridge.config"));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
    }
}
