package example.mixinmod.mixin;

import net.fabricmc.fabric.api.event.player.FabricEventBridge;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 把 Fabric 的 PlayerBlockBreakEvents.BEFORE 接到真实 26.3 的服务端入口。
 *
 * 现在 @Inject 支持“目标实例 + 原方法参数 + CallbackInfo”，所以处理方法
 * 能同时拿到 ServerPlayerGameMode 和 BlockPos；监听器返回 false 时，
 * FabricEventBridge 会调用 ci.cancel()，真正的 destroyBlock 被跳过。
 */
@Mixin(ServerPlayerGameMode.class)
public class FabricEventMixin {

    static {
        // 只在 -Dmcbridge.event.cancel=1 时挂一个“可控返回 false”的监听器，
        // 用来验证取消语义；phase=cancel 时才拒绝，避免影响正常的 3x3 测试。
        if (cancelFlag()) {
            PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, be) -> {
                if ("cancel".equals(System.getProperty("mcbridge.event.cancel.phase"))) {
                    System.out.println("[fabric-api] cancel probe at " + pos + " -> false");
                    return false;
                }
                return true;
            });
        }
    }

    private static boolean cancelFlag() {
        String v = System.getProperty("mcbridge.event.cancel");
        return "1".equals(v) || Boolean.parseBoolean(v);
    }

    @Inject(method = "destroyBlock(Lnet/minecraft/core/BlockPos;)Z", at = @At("HEAD"), cancellable = true)
    private void bridge$beforeBlockBreak(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        FabricEventBridge.fireBefore((ServerPlayerGameMode) (Object) this, pos, cir);
    }
}
