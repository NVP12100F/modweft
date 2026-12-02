package net.neoforged.bus.api;

import java.util.function.Consumer;

/** 最小 NeoForge 事件总线桩。 */
public interface IEventBus {
    void addListener(Consumer<?> listener);

    default void addListener(Class<?> eventType, Consumer<?> listener) {
    }

    default void register(Object target) {
    }

    default void post(Object event) {
    }
}
