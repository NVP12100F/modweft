package net.minecraftforge.client.event;

import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public final class ClientPlayerNetworkEvent {
    private ClientPlayerNetworkEvent() {
    }

    public static final class LoggingIn {
        public static final EventBus BUS = EmptyEventBus.INSTANCE;

        private LoggingIn() {
        }
    }
}
