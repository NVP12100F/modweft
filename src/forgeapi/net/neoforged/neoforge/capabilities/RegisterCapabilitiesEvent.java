package net.neoforged.neoforge.capabilities;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.Event;

/**
 * 能力注册窗口。真实 NeoForge 在模组构造后、注册表冻结前派发这个事件；
 * ModWeft 在 RegisterEvent 之后派发一次，provider 直接写进各个 Capability 的 map。
 */
public class RegisterCapabilitiesEvent extends Event {
    public RegisterCapabilitiesEvent() {
    }

    public <T, C> void registerBlock(BlockCapability<T, C> capability, IBlockCapabilityProvider<T, C> provider,
            Block... blocks) {
        if (capability == null || provider == null || blocks == null) {
            return;
        }
        for (Block block : blocks) {
            if (block != null) {
                capability.addBlockProvider(block, provider);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public <T, C, BE extends BlockEntity> void registerBlockEntity(BlockCapability<T, C> capability,
            BlockEntityType<BE> type, ICapabilityProvider<? super BE, C, T> provider) {
        if (capability == null || type == null || provider == null) {
            return;
        }
        capability.addBlockEntityProvider(type, (ICapabilityProvider<? super BlockEntity, C, T>) provider);
    }

    public boolean isBlockRegistered(BlockCapability<?, ?> capability, Block block) {
        return capability != null && block != null && capability.hasBlock(block);
    }

    @SuppressWarnings("unchecked")
    public <T, C, E extends Entity> void registerEntity(EntityCapability<T, C> capability, EntityType<E> type,
            ICapabilityProvider<? super E, C, T> provider) {
        if (capability == null || type == null || provider == null) {
            return;
        }
        capability.addProvider(type, (ICapabilityProvider<Entity, C, T>) provider);
    }

    public boolean isEntityRegistered(EntityCapability<?, ?> capability, EntityType<?> type) {
        return capability != null && type != null && capability.hasType(type);
    }

    public <T, C> void registerItem(ItemCapability<T, C> capability,
            ICapabilityProvider<ItemStack, C, T> provider, ItemLike... items) {
        if (capability == null || provider == null || items == null) {
            return;
        }
        for (ItemLike itemLike : items) {
            if (itemLike == null) {
                continue;
            }
            Item item = itemLike.asItem();
            if (item != null) {
                capability.addProvider(item, provider);
            }
        }
    }

    public boolean isItemRegistered(ItemCapability<?, ?> capability, Item item) {
        return capability != null && item != null && capability.hasItem(item);
    }

    public void setProxyable(BlockCapability<?, ?> capability) {
        if (capability != null) {
            capability.setProxyable(true);
        }
    }

    public void setNonProxyable(BlockCapability<?, ?> capability) {
        if (capability != null) {
            capability.setProxyable(false);
        }
    }
}