package org.spongepowered.asm.mixin.injection.callback;

/** 编译期桩：带返回值的处理方法会用到它，只是为了让处理类能被 JVM 加载。 */
public class CallbackInfoReturnable<R> extends CallbackInfo {
    private R value;

    public CallbackInfoReturnable(String name, boolean cancellable) {
        super(name, cancellable);
    }

    public void setReturnValue(R value) {
        this.value = value;
    }

    public R getReturnValue() {
        return value;
    }
}
