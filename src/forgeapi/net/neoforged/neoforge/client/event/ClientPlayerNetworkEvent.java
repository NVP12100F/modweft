package net.neoforged.neoforge.client.event;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

public class ClientPlayerNetworkEvent {
    public static class LoggingIn extends ClientPlayerNetworkEvent {
        public LoggingIn(Minecraft minecraft, ClientPacketListener listener) {
        }

        public Minecraft getMinecraft() {
            return null;
        }

        public ClientPacketListener getConnection() {
            return null;
        }
    }
}
