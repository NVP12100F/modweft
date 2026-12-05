package example.mixinmod.mixin;

import example.mixinmod.ProbeTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 用真写法验证两件事：
 *   1. @Shadow 字段：读的是目标对象的 value，写回也写到目标对象上；
 *   2. @At("RETURN")：单 return 方法里，处理代码在原方法 return 前跑，
 *      而且仍然能看到 @Shadow 字段的当前值。
 */
@Mixin(targets = "example.mixinmod.ProbeTarget")
public abstract class ShadowMixin {

    @Shadow
    public int value;

    /** @Shadow 方法：类里没有实现，加载前由加载器改写成"转发到当前目标实例"。 */
    @Shadow
    public abstract int plain();

    @Shadow
    public abstract int plainAdd(int x);

    /** static 影子方法：类里没有实现，加载前改写成"按目标类名转发"。 */
    @Shadow
    private static native int plainStatic();

    @Shadow
    private static native int plainStaticAdd(int x);

    @Inject(method = "bump", at = @At("HEAD"))
    private void beforeBump(CallbackInfo ci) {
        System.out.println("[mixinmod] shadow read at HEAD = " + value);
        value = 100;
    }

    /** 在处理方法里调用影子方法，验证返回值确实来自目标实例。 */
    @Inject(method = "bump", at = @At("HEAD"))
    private void beforeBumpShadowMethods(CallbackInfo ci) {
        System.out.println("[mixinmod] shadow method plain = " + plain());
        System.out.println("[mixinmod] shadow method plainAdd(4) = " + plainAdd(4));
        System.out.println("[mixinmod] shadow static plainStatic = " + plainStatic());
        System.out.println("[mixinmod] shadow static plainStaticAdd(4) = " + plainStaticAdd(4));
    }

    /** HEAD + CallbackInfoReturnable：真的取消，原方法体（value += 1000）不会执行。 */
    @Inject(method = "cancelable", at = @At("HEAD"), cancellable = true)
    private void cancelOriginal(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] cancelable HEAD, calling cancel()");
        cir.cancel();
    }

    /** @Inject(FIELD)：在字段访问指令之前，处理方法拿到目标实例。 */
    @Inject(method = "rawValue",
            at = @At(value = "FIELD",
                    target = "Lexample/mixinmod/ProbeTarget;value:I"))
    private void beforeFieldRead(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] @Inject(FIELD) before read, value = " + value);
    }

    @Inject(method = "set",
            at = @At(value = "FIELD",
                    target = "Lexample/mixinmod/ProbeTarget;value:I"))
    private void beforeFieldWrite(CallbackInfo ci) {
        System.out.println("[mixinmod] @Inject(FIELD) before write, value = " + value);
    }

    /** @Redirect(FIELD) 写路径：处理方法收 (receiver, value)，自己决定怎么写。 */
    @Redirect(method = "set",
            at = @At(value = "FIELD",
                    target = "Lexample/mixinmod/ProbeTarget;value:I"))
    private void redirectValueWrite(ProbeTarget self, int v) {
        System.out.println("[mixinmod] @Redirect(FIELD) write value = " + v);
        self.value = v + 10;
    }

    /** HEAD + CallbackInfoReturnable：取消原方法并直接返回 777。 */
    @Inject(method = "returnable", at = @At("HEAD"), cancellable = true)
    private void returnableOriginal(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] returnable HEAD, setReturnValue(777) + cancel()");
        cir.setReturnValue(777);
        cir.cancel();
    }

    /** 引用返回类型：setReturnValue 走 checkcast 路径。 */
    @Inject(method = "returnableString", at = @At("HEAD"), cancellable = true)
    private void returnableStringOriginal(CallbackInfoReturnable<String> cir) {
        System.out.println("[mixinmod] returnableString HEAD, setReturnValue(bridge) + cancel()");
        cir.setReturnValue("bridge");
        cir.cancel();
    }

    /** boolean 返回类型：setReturnValue 走 takeReturnValueZ。 */
    @Inject(method = "returnableBool", at = @At("HEAD"), cancellable = true)
    private void returnableBoolOriginal(CallbackInfoReturnable<Boolean> cir) {
        System.out.println("[mixinmod] returnableBool HEAD, setReturnValue(false) + cancel()");
        cir.setReturnValue(false);
        cir.cancel();
    }

    @Inject(method = "read", at = @At("RETURN"))
    private void atReturn(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] shadow read at RETURN = " + value);
    }

    /** 三条 return 都会跑到这里：证明 RETURN 不再退化成"只有单 return 才支持"。 */
    @Inject(method = "pick", at = @At("RETURN"))
    private void atPickReturn(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] pick RETURN point");
    }

    /** ordinal=2：只命中 pick() 的第三条 return（return 0）。 */
    @Inject(method = "pick", at = @At(value = "RETURN", ordinal = 2))
    private void atPickThirdReturn(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] pick third RETURN point");
    }

    /** 在 composed() 调 read() 之前插入：@At("INVOKE") 的取证。 */
    @Inject(method = "composed",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;read()I"))
    private void beforeReadCall(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] @Inject before read() call");
    }

    /** ordinal=1：同一个方法里 read() 被调两次，只在第二次前插桩。 */
    @Inject(method = "twice",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;read()I",
                    ordinal = 1))
    private void beforeSecondRead(CallbackInfoReturnable<Integer> cir) {
        System.out.println("[mixinmod] @Inject before second read() call");
    }

    /**
     * 把 composed() 里那句 read() 换成 42：真按 at.target 找到那条 invoke 指令，
     * 再把常量池下标指到本类追加的静态桥。
     */
    @Redirect(method = "composed",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;read()I"))
    private int redirectRead(ProbeTarget self) {
        System.out.println("[mixinmod] @Redirect intercepted read()");
        return 42;
    }

    /** @Redirect(FIELD)：把 getfield 换成处理方法，读 value 直接返回 555。 */
    @Redirect(method = "rawValue",
            at = @At(value = "FIELD",
                    target = "Lexample/mixinmod/ProbeTarget;value:I"))
    private int redirectValueField(ProbeTarget self) {
        System.out.println("[mixinmod] @Redirect(FIELD) read value");
        return 555;
    }

    /** 带参 @Redirect：桥把 (3,4) 装箱后交过来，这里返回 99。 */
    @Redirect(method = "sum",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;add(II)I"))
    private int redirectAdd(ProbeTarget self, int a, int b) {
        System.out.println("[mixinmod] @Redirect intercepted add(" + a + "," + b + ")");
        return 99;
    }

    /** 静态目标：处理方法的参数表里没有 receiver。 */
    @Redirect(method = "staticSum",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;mul(II)I"))
    private int redirectMul(int a, int b) {
        System.out.println("[mixinmod] @Redirect intercepted static mul(" + a + "," + b + ")");
        return 77;
    }

    /** @ModifyArg：不改调用本身，只把第一个参数 3 改成 13。 */
    @ModifyArg(method = "adjusted",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;add(II)I"),
            index = 0)
    private int changeFirstArg(int a) {
        System.out.println("[mixinmod] @ModifyArg saw first arg " + a);
        return a + 10;
    }

    /** 静态目标的 @ModifyArg：处理方法只有"被改的那一个参数"。 */
    @ModifyArg(method = "staticAdjusted",
            at = @At(value = "INVOKE",
                    target = "Lexample/mixinmod/ProbeTarget;mul(II)I"),
            index = 0)
    private int changeStaticFirstArg(int a) {
        System.out.println("[mixinmod] @ModifyArg static saw first arg " + a);
        return 30;
    }
}
