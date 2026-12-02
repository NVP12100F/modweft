package net.neoforged.neoforge.client.event;

import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.gui.GuiLayer;

public class RegisterGuiLayersEvent {
    public RegisterGuiLayersEvent() {
    }

    public void registerBelow(Identifier layer, Identifier anchor, GuiLayer guiLayer) {
    }

    public void registerAbove(Identifier layer, Identifier anchor, GuiLayer guiLayer) {
    }
}
