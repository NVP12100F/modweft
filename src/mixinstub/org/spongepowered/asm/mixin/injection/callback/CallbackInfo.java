package org.spongepowered.asm.mixin.injection.callback;

/** 编译期桩：现在只用来验证"带 CallbackInfo 的处理方法会被明确跳过"。 */
public class CallbackInfo {
    private final String name;
    private final boolean cancellable;
    private boolean cancelled;

    public CallbackInfo(String name, boolean cancellable) {
        this.name = name;
        this.cancellable = cancellable;
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }
}
