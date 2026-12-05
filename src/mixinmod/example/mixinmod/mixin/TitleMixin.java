package example.mixinmod.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 目标方法只写名字 "init"，描述符由加载器去 TitleScreen.class 里查。
 * TAIL 这条用来证明"注入点在方法返回前"也是真的（HEAD 那条跑在方法入口）。
 */
@Mixin(targets = "net.minecraft.client.gui.screens.TitleScreen")
public class TitleMixin {

    @Inject(method = "init", at = @At("HEAD"))
    private void bridge$onTitleInitHead(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: TitleScreen#init HEAD (name-only lookup)");
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void bridge$onTitleInitTail(CallbackInfo ci) {
        System.out.println("[mixinmod] real @Mixin fired: TitleScreen#init TAIL");
    }
}
