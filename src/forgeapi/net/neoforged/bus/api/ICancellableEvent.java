package net.neoforged.bus.api;

/** 可取消事件的兼容接口。 */
public interface ICancellableEvent {
    default void setCanceled(boolean canceled) {
        if (this instanceof Event event) {
            event.setCanceled(canceled);
        }
    }

    default boolean isCanceled() {
        return this instanceof Event event && event.isCanceled();
    }
}
