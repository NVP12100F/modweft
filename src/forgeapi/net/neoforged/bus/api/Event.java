package net.neoforged.bus.api;

/** 所有 NeoForge 事件的基类。 */
public class Event {
    private boolean canceled;

    public boolean isCanceled() {
        return canceled;
    }

    public void setCanceled(boolean canceled) {
        this.canceled = canceled;
    }
}
