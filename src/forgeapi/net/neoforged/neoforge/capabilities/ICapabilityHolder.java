package net.neoforged.neoforge.capabilities;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 把 NeoForge 补在原版类上的 {@code getCapability} 用接口默认方法补回来。
 * Agent 在 NeoForge 模式下把本接口挂到 Level / BlockEntity / ItemStack / Entity 上，
 * 模组里 {@code level.getCapability(...)} 这类 invokevirtual 就能解析到默认方法。
 */
public interface ICapabilityHolder {

    /** Level 用的五参版本。 */
    default <T, C> T getCapability(BlockCapability<T, C> capability, BlockPos pos, BlockState state,
            BlockEntity blockEntity, C context) {
        if (!(this instanceof Level)) {
            return null;
        }
        Level level = (Level) (Object) this;
        BlockState actual = state != null ? state : level.getBlockState(pos);
        BlockEntity be = blockEntity;
        if (be == null && level.getBlockEntity(pos) != null) {
            be = level.getBlockEntity(pos);
        }
        return capability.getCapability(level, pos, actual, be, context);
    }

    /** Level 用的三参版本（context 显式传）。 */
    default <T, C> T getCapability(BlockCapability<T, C> capability, BlockPos pos, C context) {
        if (!(this instanceof Level)) {
            return null;
        }
        Level level = (Level) (Object) this;
        return getCapability(capability, pos, level.getBlockState(pos), null, context);
    }

    /** BlockEntity 用的两参版本。 */
    default <T, C> T getCapability(BlockCapability<T, C> capability, C context) {
        if (!(this instanceof BlockEntity)) {
            return null;
        }
        BlockEntity be = (BlockEntity) (Object) this;
        if (be.getLevel() == null) {
            return null;
        }
        return capability.getCapability(be.getLevel(), be.getBlockPos(), be.getBlockState(), be, context);
    }

    /** ItemStack 用的版本。 */
    default <T, C> T getCapability(ItemCapability<T, C> capability, C context) {
        if (!(((Object) this) instanceof ItemStack)) {
            return null;
        }
        return capability.getCapability((ItemStack) (Object) this, context);
    }

    /** Entity 用的版本。 */
    default <T, C> T getCapability(EntityCapability<T, C> capability, C context) {
        if (!(this instanceof Entity)) {
            return null;
        }
        return capability.getCapability((Entity) (Object) this, context);
    }
}