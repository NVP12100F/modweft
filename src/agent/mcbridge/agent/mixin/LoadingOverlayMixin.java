package mcbridge.agent.mixin;

import mcbridge.agent.VanillaSplash;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LoadingOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 原版加载画面叠加层。
 *
 * <p>不在 Agent 里手改 LoadingOverlay 字节码——那个方法带 StackMapTable，
 * 手写注入很容易把帧改坏，表现为加载页整块变黑。交给真实 Mixin 在 TAIL 注入，
 * 原版先画完 Mojang 标志和进度条，再补 ModWeft 字标。</p>
 */
@Mixin(LoadingOverlay.class)
public abstract class LoadingOverlayMixin {

    @Inject(method = "<init>", at = @At("TAIL"))
    private void modweft$bindOverlay(CallbackInfo ci) {
        VanillaSplash.bind(this);
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void modweft$drawWordmark(GuiGraphicsExtractor graphics,
                                      int mouseX, int mouseY, float partialTick,
                                      CallbackInfo ci) {
        VanillaSplash.render(graphics);
    }
}
