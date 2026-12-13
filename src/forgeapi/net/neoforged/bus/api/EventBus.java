package net.neoforged.bus.api;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 可用的 NeoForge 事件总线。
 *
 * <p>支持 {@code @SubscribeEvent}、{@code addListener}、优先级、取消状态和
 * {@code EventBusSubscriber} 注册。它不是官方 EventBus 的逐行复刻，但语义
 * 足够覆盖模组常用的 common/client setup、注册和自定义事件。
 */
public final class EventBus implements IEventBus {
    public static final EventBus INSTANCE = new EventBus();

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<Object, List<Listener>> byOwner = new IdentityHashMap<>();

    private EventBus() {
    }

    private static final class Listener {
        final Class<?> eventType;
        final Consumer<Object> consumer;
        final EventPriority priority;
        final boolean receiveCanceled;
        final Object owner;

        Listener(Class<?> eventType, Consumer<Object> consumer, EventPriority priority,
                 boolean receiveCanceled, Object owner) {
            this.eventType = eventType;
            this.consumer = consumer;
            this.priority = priority == null ? EventPriority.NORMAL : priority;
            this.receiveCanceled = receiveCanceled;
            this.owner = owner;
        }
    }

    @Override
    public void register(Object target) {
        if (target == null) return;
        scan(target.getClass(), target);
    }

    /** 供 ModWeft host 注册只有静态监听方法的 @EventBusSubscriber 类。 */
    public void register(Class<?> type) {
        if (type == null) return;
        scan(type, null);
    }

    private void scan(Class<?> type, Object target) {
        int before = listeners.size();
        Class<?> current = type;
        while (current != null && current != Object.class) {
            for (Method method : current.getDeclaredMethods()) {
                SubscribeEvent annotation = method.getAnnotation(SubscribeEvent.class);
                if (annotation == null || method.getParameterCount() != 1) continue;
                method.setAccessible(true);
                if (!Modifier.isStatic(method.getModifiers()) && target == null) continue;
                Class<?> eventType = method.getParameterTypes()[0];
                Object receiver = Modifier.isStatic(method.getModifiers()) ? null : target;
                Consumer<Object> consumer = event -> {
                    try {
                        method.invoke(receiver, event);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getCause() == null ? e : e.getCause();
                        throw new RuntimeException("event listener failed: " + method, cause);
                    } catch (ReflectiveOperationException e) {
                        throw new RuntimeException("event listener failed: " + method, e);
                    }
                };
                add(new Listener(eventType, consumer, annotation.priority(),
                        annotation.receiveCanceled(), target));
            }
            current = current.getSuperclass();
        }
        System.out.println("[eventbus] registered " + type.getName()
                + " (" + (listeners.size() - before) + " listener(s))");
    }

    @Override
    public <T extends Event> void addListener(Consumer<T> listener) {
        addListener(EventPriority.NORMAL, false, null, listener);
    }

    @Override
    public <T extends Event> void addListener(Class<T> eventType, Consumer<T> listener) {
        addListener(EventPriority.NORMAL, false, eventType, listener);
    }

    @Override
    public <T extends Event> void addListener(EventPriority priority, Consumer<T> listener) {
        addListener(priority, false, null, listener);
    }

    @Override
    public <T extends Event> void addListener(EventPriority priority, Class<T> eventType,
                                              Consumer<T> listener) {
        addListener(priority, false, eventType, listener);
    }

    @Override
    public <T extends Event> void addListener(EventPriority priority, boolean receiveCanceled,
                                              Consumer<T> listener) {
        addListener(priority, receiveCanceled, null, listener);
    }

    @Override
    public <T extends Event> void addListener(EventPriority priority, boolean receiveCanceled,
                                              Class<T> eventType, Consumer<T> listener) {
        if (listener == null) return;
        add(new Listener(eventType, (Consumer) listener, priority, receiveCanceled, null));
    }

    @Override
    public <T extends Event> void addListener(boolean receiveCanceled, Consumer<T> listener) {
        addListener(EventPriority.NORMAL, receiveCanceled, null, listener);
    }

    @Override
    public <T extends Event> void addListener(boolean receiveCanceled, Class<T> eventType,
                                              Consumer<T> listener) {
        addListener(EventPriority.NORMAL, receiveCanceled, eventType, listener);
    }

    private void add(Listener listener) {
        listeners.add(listener);
        if (listener.owner != null) {
            byOwner.computeIfAbsent(listener.owner, k -> new ArrayList<>()).add(listener);
        }
    }

    @Override
    public void unregister(Object target) {
        if (target == null) return;
        List<Listener> owned = byOwner.remove(target);
        if (owned != null) {
            listeners.removeAll(owned);
        }
    }

    @Override
    public <T extends Event> T post(T event) {
        if (event == null) return null;
        List<Listener> snapshot = new ArrayList<>(listeners);
        snapshot.sort((a, b) -> Integer.compare(a.priority.ordinal(), b.priority.ordinal()));
        for (Listener listener : snapshot) {
            if (listener.eventType != null && !listener.eventType.isInstance(event)) continue;
            if (isCanceled(event) && !listener.receiveCanceled) continue;
            try {
                listener.consumer.accept(event);
            } catch (ClassCastException ignored) {
                // addListener(Consumer) 没有显式事件类型；监听器自己会在 lambda
                // 入口做强转，类型不匹配时这里跳过，而不是中断整条总线。
            } catch (Throwable t) {
                System.out.println("[eventbus] listener failed for "
                        + event.getClass().getName() + ": " + t);
                t.printStackTrace(System.out);
            }
        }
        return event;
    }

    @Override
    public <T extends Event> T post(EventPriority priority, T event) {
        if (priority == null) return post(event);
        List<Listener> snapshot = new ArrayList<>(listeners);
        snapshot.sort((a, b) -> Integer.compare(a.priority.ordinal(), b.priority.ordinal()));
        for (Listener listener : snapshot) {
            if (listener.priority.ordinal() < priority.ordinal()) continue;
            if (listener.eventType != null && !listener.eventType.isInstance(event)) continue;
            if (isCanceled(event) && !listener.receiveCanceled) continue;
            try {
                listener.consumer.accept(event);
            } catch (ClassCastException ignored) {
            } catch (Throwable t) {
                System.out.println("[eventbus] listener failed for "
                        + event.getClass().getName() + ": " + t);
            }
        }
        return event;
    }

    @Override
    public void start() {
        // 官方 EventBus 用 start() 启动物流线程；ModWeft 的派发是同步的。
    }

    public int listenerCount() {
        return listeners.size();
    }

    private static boolean isCanceled(Object event) {
        if (event instanceof Event e) return e.isCanceled();
        try {
            Object value = event.getClass().getMethod("isCanceled").invoke(event);
            return value instanceof Boolean b && b;
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }
}
