package example.mixinmod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 全部按真 Mixin 的写法：@Mixin(targets=...)、@Inject(method=..., at=@At("HEAD"))。
 * 这里把四种情况混在一起，专门为了验证加载器的取舍：
 *   · run()V        —— 声明里带描述符
 *   · run           —— 只写方法名，加载器自己去目标类字节里查描述符
 *   · CallbackInfo  —— 接受，传桩对象进去；ci.cancel() 会被明确警告"忽略"
 *   · @At("RETURN") —— 单 return 方法转成 TAIL（run() 正好只有一条 return）
 */
@Mixin(targets = "net.minecraft.client.Minecraft")
public class RunMixin {

    @Inject(method = "run()V", at = @At("HEAD"))
    private void bridge$onRunHead(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: Minecraft#run HEAD (descriptor form)");
    }

    @Inject(method = "run", at = @At("HEAD"))
    private void bridge$onRunHeadByName(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: Minecraft#run HEAD (name-only form)");
    }

    @Inject(method = "run", at = @At("HEAD"))
    private void bridge$onRunHeadWithInfo(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: Minecraft#run HEAD (CallbackInfo form)");
        // 桩对象送进来了。不要在 Minecraft#run 上 cancel —— 那会把主循环直接返回；
        // 真正的 cancel 语义由 ProbeTarget#cancelable 那条用例验证。

    }

    @Inject(method = "run", at = @At("TAIL"))
    private void bridge$onRunTail(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: Minecraft#run TAIL");
    }

    @Inject(method = "run", at = @At("RETURN"))
    private void bridge$onRunReturnPoint(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: Minecraft#run RETURN");
    }
}
