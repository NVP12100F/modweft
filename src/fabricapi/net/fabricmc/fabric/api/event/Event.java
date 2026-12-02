package net.fabricmc.fabric.api.event;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.resources.Identifier;

/**
 * Fabric API 事件的最小桩。
 *
 * 必须保留真实 Event 的 invoker 字段：Fabric API 自己的 ArrayBackedEvent
 * 继承这个类，并在 update() 里写 this.invoker。之前只有 listeners 列表，
 * 导致 Fabric API 的 ClientLifecycleEvents 初始化时 NoSuchFieldError。
 */
public class Event<T> {
    protected volatile T invoker;
    public static final Identifier DEFAULT_PHASE = Identifier.fromNamespaceAndPath("fabric", "default");

    private final List<T> listeners = new CopyOnWriteArrayList<>();

    public final T invoker() {
        return invoker;
    }

    public void register(T listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void register(Identifier phase, T listener) {
        register(listener);
    }

    public void addPhaseOrdering(Identifier firstPhase, Identifier secondPhase) {
    }

    public List<T> listeners() {
        return listeners;
    }
}
