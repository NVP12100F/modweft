package net.neoforged.bus.api;

import java.util.function.Consumer;

/** NeoForge 事件总线。实现与官方 EventBus 的常用方法签名保持一致。 */
public interface IEventBus {
    void register(Object target);

    <T extends Event> void addListener(Consumer<T> listener);

    <T extends Event> void addListener(Class<T> eventType, Consumer<T> listener);

    <T extends Event> void addListener(EventPriority priority, Consumer<T> listener);

    <T extends Event> void addListener(EventPriority priority, Class<T> eventType, Consumer<T> listener);

    <T extends Event> void addListener(EventPriority priority, boolean receiveCanceled, Consumer<T> listener);

    <T extends Event> void addListener(EventPriority priority, boolean receiveCanceled,
                                       Class<T> eventType, Consumer<T> listener);

    <T extends Event> void addListener(boolean receiveCanceled, Consumer<T> listener);

    <T extends Event> void addListener(boolean receiveCanceled, Class<T> eventType, Consumer<T> listener);

    void unregister(Object target);

    <T extends Event> T post(T event);

    <T extends Event> T post(EventPriority priority, T event);

    void start();
}
