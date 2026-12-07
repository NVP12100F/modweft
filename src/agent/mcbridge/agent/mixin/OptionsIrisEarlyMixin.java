package mcbridge.agent.mixin;

import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Iris 的早期初始化替代品。
 *
 * <p>Iris 自带的 {@code MixinOptions_Entrypoint} 把回调注入到
 * {@code Minecraft.<init>} 里 {@code new Options(...)} 这条 INVOKE 之前。
 * Mixin 0.8.7 在这条构造器内的 INVOKE 注入上会生成损坏的常量池索引，
 * 表现为 {@code VerifyError: Illegal type at constant pool entry ...}。
 * 我们在 {@code Options.<init>} 的 TAIL 做同一件事：此时 Options 已经构造完，
 * 但 Minecraft 还没继续到 GlBackend，Iris 的 irisConfig 已经可用。</p>
 */
@Mixin(Options.class)
public abstract class OptionsIrisEarlyMixin {

    private static boolean modweft$irisEarlyInitialized;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void modweft$initIris(CallbackInfo ci) {
        if (modweft$irisEarlyInitialized) {
            return;
        }
        modweft$irisEarlyInitialized = true;
        try {
            mcbridge.agent.MixinBridge.definePendingAnonymous(Options.class);
        } catch (Throwable t) {
            System.out.println("[agent] anonymous synthetic predefine failed: " + t);
        }
        try {
            Class<?> irisClass = Class.forName(
                    "net.irisshaders.iris.Iris", true, Options.class.getClassLoader());
            Object iris = irisClass.getConstructor().newInstance();
            irisClass.getMethod("onEarlyInitialize").invoke(iris);
            System.out.println("[agent] Iris early init after Options.<init>");
        } catch (ClassNotFoundException ignored) {
            // Iris 未安装，保持原版行为。
        } catch (Throwable t) {
            System.out.println("[agent] Iris early init failed: " + t);
            t.printStackTrace(System.out);
        }
    }
}
