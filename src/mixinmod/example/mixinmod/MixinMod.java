package example.mixinmod;

import example.mixinmod.mixin.ProbeTarget;

/** 一个按"真 Fabric 模组"写的入口，用来证明 mixins.json 这条路和入口点是分开的。 */
public final class MixinMod {

    private MixinMod() {}

    public static void onInitialize() {
        System.out.println("[mixinmod] entrypoint onInitialize");

        // 这段是 @Shadow / @At("RETURN") 的运行时取证：
        // 目标对象初始 value=7；HEAD 处理里读到 7、写成 100、写回目标；
        // 原方法再 +1 → 101；read() 的 RETURN 处理应看到 101。
        ProbeTarget target = new ProbeTarget();
        System.out.println("[mixinmod] probe target initial = " + target.value);
        target.bump();
        System.out.println("[mixinmod] probe target after bump = " + target.value);
        System.out.println("[mixinmod] probe target read = " + target.read());
        System.out.println("[mixinmod] probe target composed = " + target.composed());
        System.out.println("[mixinmod] probe target pick(1) = " + target.pick(1));
        System.out.println("[mixinmod] probe target pick(-1) = " + target.pick(-1));
        System.out.println("[mixinmod] probe target pick(0) = " + target.pick(0));
        System.out.println("[mixinmod] probe target sum = " + target.sum());
        System.out.println("[mixinmod] probe target staticSum = " + target.staticSum());
        System.out.println("[mixinmod] probe target twice = " + target.twice());
        System.out.println("[mixinmod] probe target adjusted = " + target.adjusted());
        System.out.println("[mixinmod] probe target staticAdjusted = " + target.staticAdjusted());
        System.out.println("[mixinmod] probe target cancelable = " + target.cancelable());
        System.out.println("[mixinmod] probe target value after cancel = " + target.value);
        System.out.println("[mixinmod] probe target returnable = " + target.returnable());
        System.out.println("[mixinmod] probe target value after returnable = " + target.value);
        System.out.println("[mixinmod] probe target returnableString = " + target.returnableString());
        System.out.println("[mixinmod] probe target returnableBool = " + target.returnableBool());
        System.out.println("[mixinmod] probe target value after returnables = " + target.value);
        target.set(5);
        System.out.println("[mixinmod] probe target value after set = " + target.value);
        System.out.println("[mixinmod] probe target rawValue = " + target.rawValue());
    }
}
