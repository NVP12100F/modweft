package example.mixinmod.mixin;

import example.mixinmod.AdvancedTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(AdvancedTarget.class)
public class AdvancedMixin {

    @Inject(method = "<init>", at = @At("TAIL"))
    private void afterConstructor(int initial, CallbackInfo ci) {
        AdvancedTarget self = (AdvancedTarget) (Object) this;
        self.value += 1000;
        System.out.println("[mixinmod] @Inject(<init> TAIL), initial=" + initial + ", value=" + self.value);
    }

    @ModifyVariable(method = "localUser", at = @At("STORE"), index = 2)
    private int modifyLocal(int value) {
        System.out.println("[mixinmod] @ModifyVariable local value=" + value);
        return value + 5;
    }

    @ModifyConstant(method = "constantUser", constant = @Constant(intValue = 5))
    private int modifyConstant(int value) {
        System.out.println("[mixinmod] @ModifyConstant saw " + value);
        return 50;
    }

    @ModifyArgs(method = "maxUser", at = @At(value = "INVOKE", target = "Ljava/lang/Math;max(II)I"))
    private void modifyArgs(Args args) {
        System.out.println("[mixinmod] @ModifyArgs saw " + args.get(0) + "," + args.get(1));
        args.set(0, 100);
        args.set(1, 200);
    }

    @Redirect(method = "join", at = @At(value = "INVOKE",
            target = "Lexample/mixinmod/AdvancedTarget$Helper;join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"))
    private String redirectJoin(String a, String b) {
        System.out.println("[mixinmod] @Redirect join(" + a + "," + b + ")");
        return "[" + a + "|" + b + "]";
    }

    @Overwrite
    public int overwritten() {
        System.out.println("[mixinmod] @Overwrite overwritten()");
        return 99;
    }
}
