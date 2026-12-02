package net.minecraftforge.common;

import java.util.Collection;
import java.util.Collections;
import java.util.function.Consumer;
import net.minecraftforge.eventbus.api.listener.EventListener;

/** 26.3 的 EVENT_BUS 同时提供新的 addListener 和旧的按类注册。 */
public class EventBusMigrationHelper {
    public static final EventBusMigrationHelper INSTANCE = new EventBusMigrationHelper();

    public Collection<?> register(Class<?> target) {
        return Collections.emptyList();
    }

    public Collection<?> register(Object target) {
        return Collections.emptyList();
    }

    public EventListener addListener(Consumer<?> listener) {
        return null;
    }
}
