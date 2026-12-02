package net.neoforged.bus.api;

public final class EventBus implements IEventBus {
    public static final EventBus INSTANCE = new EventBus();

    private EventBus() {
    }

    @Override
    public void addListener(java.util.function.Consumer<?> listener) {
    }
}
