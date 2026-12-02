package net.fabricmc.fabric.api.event.player;

import net.fabricmc.fabric.api.event.Event;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fabric API 的玩家破坏方块事件桩。
 *
 * 26.3 的回调签名就是这五个参数 + boolean 返回值（false = 取消破坏）。
 * 宿主侧还没接这个事件时，注册本身至少不会让模组入口崩掉。
 */
public final class PlayerBlockBreakEvents {

    public static final Event<Before> BEFORE = new Event<>();
    public static final Event<After> AFTER = new Event<>();

    private PlayerBlockBreakEvents() {}

    @FunctionalInterface
    public interface Before {
        boolean beforeBlockBreak(Level level, Player player, BlockPos pos,
                                 BlockState state, BlockEntity blockEntity);
    }

    @FunctionalInterface
    public interface After {
        void afterBlockBreak(Level level, Player player, BlockPos pos,
                             BlockState state, BlockEntity blockEntity);
    }
}
