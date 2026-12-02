package net.minecraftforge.event.server;

import net.minecraftforge.eventbus.api.bus.EmptyEventBus;
import net.minecraftforge.eventbus.api.bus.EventBus;

public class ServerAboutToStartEvent {
    public static final EventBus BUS = EmptyEventBus.INSTANCE;

    public ServerAboutToStartEvent() {
    }
}
