package net.minecraftforge.eventbus.api.bus;

import java.util.function.Consumer;
import net.minecraftforge.eventbus.api.listener.EventListener;

/** 最小 Forge 事件总线桩：只接受监听器，不派发事件。 */
public interface EventBus {
    EventListener addListener(Consumer<?> listener);

    default void register(Object target) {
    }

    default void post(Object event) {
    }
}
