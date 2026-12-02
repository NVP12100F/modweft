package org.spongepowered.asm.mixin.injection.callback;

/** 编译期桩：@Inject(locals = LocalCapture.CAPTURE_*) 引用的常量。 */
public final class LocalCapture {
    public static final int NO_CAPTURE = 0;
    public static final int CAPTURE_FAILSOFT = 1;
    public static final int CAPTURE_FAILHARD = 2;
    public static final int CAPTURE_FAILEXCEPTION = 3;

    private LocalCapture() {}
}
