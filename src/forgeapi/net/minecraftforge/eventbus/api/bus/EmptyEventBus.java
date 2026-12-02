package net.minecraftforge.eventbus.api.bus;

import java.util.function.Consumer;
import net.minecraftforge.eventbus.api.listener.EventListener;

public final class EmptyEventBus implements EventBus {
    public static final EmptyEventBus INSTANCE = new EmptyEventBus();

    private EmptyEventBus() {
    }

    @Override
    public EventListener addListener(Consumer<?> listener) {
        return new EventListener() {
        };
    }
}
