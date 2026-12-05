package example.mixinmod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import example.mixinmod.AdvancedTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AdvancedTarget.class)
public class ExtrasMixin {

    @WrapOperation(method = "minUser", at = @At(value = "INVOKE",
            target = "Ljava/lang/Math;min(II)I"))
    private int wrapMin(int a, int b, Operation<Integer> original) {
        int vanilla = original.call(a, b);
        System.out.println("[mixinmod] MixinExtras @WrapOperation min(" + a + "," + b + ") = " + vanilla);
        return vanilla * 10;
    }
}
