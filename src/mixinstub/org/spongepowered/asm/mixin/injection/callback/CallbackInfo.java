package org.spongepowered.asm.mixin.injection.callback;

/** 编译期桩：现在只用来验证"带 CallbackInfo 的处理方法会被明确跳过"。 */
public class CallbackInfo {
    private boolean cancelled;

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled;
    }
}
