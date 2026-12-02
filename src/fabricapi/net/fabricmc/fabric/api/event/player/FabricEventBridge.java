package net.fabricmc.fabric.api.event.player;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;

/**
 * 宿主侧的 Fabric 事件派发。
 *
 * 现在只做 PlayerBlockBreakEvents.BEFORE：从 ServerPlayerGameMode 上取
 * level/player/destroyPos，再把 BEFORE 的监听器逐个跑一遍。
 * 这是最小实现，不冒充完整 Fabric API 的事件阶段/优先级。
 */
public final class FabricEventBridge {

    private static final Field LEVEL;
    private static final Field PLAYER;
    private static final Field DESTROY_POS;

    static {
        Field level = null;
        Field player = null;
        Field destroyPos = null;
        try {
            level = ServerPlayerGameMode.class.getDeclaredField("level");
            player = ServerPlayerGameMode.class.getDeclaredField("player");
            destroyPos = ServerPlayerGameMode.class.getDeclaredField("destroyPos");
            level.setAccessible(true);
            player.setAccessible(true);
            destroyPos.setAccessible(true);
        } catch (Throwable t) {
            System.out.println("[fabric-api] event bridge fields unavailable: " + t);
        }
        LEVEL = level;
        PLAYER = player;
        DESTROY_POS = destroyPos;
    }

    private FabricEventBridge() {}

    /** 在 ServerPlayerGameMode.destroyBlock 的 HEAD 调用。 */
    public static boolean fireBefore(ServerPlayerGameMode mode) {
        try {
            if (LEVEL == null || PLAYER == null || DESTROY_POS == null) {
                return true;
            }
            BlockPos pos = (BlockPos) DESTROY_POS.get(mode);
            return fireBefore(mode, pos);
        } catch (Throwable t) {
            System.out.println("[fabric-api] BEFORE dispatch failed: " + t);
            return true;
        }
    }

    /**
     * HEAD 注入的“方法参数 + CallbackInfo”入口：位置直接由注入点传入，
     * 不再依赖 destroyPos 字段；监听器返回 false 时调用 ci.cancel()，
     * 注入点就会跳过原方法并返回 false。
     */
    public static boolean fireBefore(ServerPlayerGameMode mode, BlockPos pos, CallbackInfo ci) {
        boolean allow = fireBefore(mode, pos);
        if (!allow && ci != null) {
            System.out.println("[fabric-api] BEFORE cancelled at " + pos
                    + " —— destroyBlock will return false");
            ci.cancel();
        }
        return allow;
    }

    public static boolean fireBefore(ServerPlayerGameMode mode, BlockPos pos) {
        try {
            if (LEVEL == null || PLAYER == null || pos == null) {
                return true;
            }
            ServerLevel level = (ServerLevel) LEVEL.get(mode);
            ServerPlayer player = (ServerPlayer) PLAYER.get(mode);
            if (level == null || player == null) {
                return true;
            }
            BlockState state = level.getBlockState(pos);
            BlockEntity be = level.getBlockEntity(pos);
            return fireBefore(level, player, pos, state, be);
        } catch (Throwable t) {
            System.out.println("[fabric-api] BEFORE dispatch failed: " + t);
            return true;
        }
    }

    public static boolean fireBefore(Level level, Player player, BlockPos pos,
                                     BlockState state, BlockEntity be) {
        boolean allow = true;
        int count = 0;
        for (Object listener : PlayerBlockBreakEvents.BEFORE.listeners()) {
            if (!(listener instanceof PlayerBlockBreakEvents.Before before)) {
                continue;
            }
            count++;
            try {
                if (!before.beforeBlockBreak(level, player, pos, state, be)) {
                    allow = false;
                }
            } catch (Throwable t) {
                System.out.println("[fabric-api] BEFORE listener threw: " + t);
            }
        }
        net.minecraft.world.item.ItemStack stack = player.getMainHandItem();
        String debug = System.getProperty("mcbridge.debug.events");
        if ("1".equals(debug) || Boolean.parseBoolean(debug)) {
            System.out.println("[fabric-api] BEFORE at " + pos + ", listeners=" + count
                    + ", allow=" + allow
                    + ", shovel=" + state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL)
                    + ", sneak=" + player.isShiftKeyDown()
                    + ", item=" + stack.getItem()
                    + ", correctStack=" + stack.isCorrectToolForDrops(state)
                    + ", correctPlayer=" + player.hasCorrectToolForDrops(state)
                    + ", maxDamage=" + stack.getMaxDamage()
                    + ", damage=" + stack.getDamageValue()
                    + ", creative=" + player.isCreative());
        } else {
            System.out.println("[fabric-api] BEFORE at " + pos + ", listeners=" + count
                    + ", allow=" + allow);
        }
        return allow;
    }
}
