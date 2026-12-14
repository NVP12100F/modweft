package net.neoforged.neoforge.capabilities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 方块能力。providers 按 Block 索引，另外按 BlockEntityType 记一份，
 * 这样 registerBlockEntity 注册的提供者对子类方块同样生效。
 */
public final class BlockCapability<T, C> extends BaseCapability<T, C> {
    final Map<Block, List<IBlockCapabilityProvider<T, C>>> providers = new LinkedHashMap<>();
    final Map<BlockEntityType<?>, List<ICapabilityProvider<? super BlockEntity, C, T>>> blockEntityProviders =
            new LinkedHashMap<>();

    private static final List<BlockCapability<?, ?>> ALL = new ArrayList<>();

    private boolean proxyable = true;

    private BlockCapability(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        super(name, typeClass, contextClass);
        synchronized (ALL) {
            ALL.add(this);
        }
    }

    public static <T, C> BlockCapability<T, C> create(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        return new BlockCapability<>(name, typeClass, contextClass);
    }

    public static <T> BlockCapability<T, Void> createVoid(Identifier name, Class<T> typeClass) {
        return new BlockCapability<>(name, typeClass, Void.class);
    }

    public static <T> BlockCapability<T, net.minecraft.core.Direction> createSided(
            Identifier name, Class<T> typeClass) {
        return new BlockCapability<>(name, typeClass, net.minecraft.core.Direction.class);
    }

    public static synchronized List<BlockCapability<?, ?>> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(ALL));
    }

    public static synchronized List<BlockCapability<?, ?>> getAllProxyable() {
        List<BlockCapability<?, ?>> out = new ArrayList<>();
        for (BlockCapability<?, ?> cap : ALL) {
            if (cap.isProxyable()) {
                out.add(cap);
            }
        }
        return Collections.unmodifiableList(out);
    }

    public boolean isProxyable() {
        return proxyable;
    }

    void setProxyable(boolean proxyable) {
        this.proxyable = proxyable;
    }

    @SuppressWarnings("unchecked")
    public T getCapability(Level level, BlockPos pos, BlockState state, BlockEntity blockEntity, C context) {
        if (state != null) {
            List<IBlockCapabilityProvider<T, C>> list = providers.get(state.getBlock());
            if (list != null) {
                for (IBlockCapabilityProvider<T, C> provider : list) {
                    T value = provider.getCapability(level, pos, state, blockEntity, context);
                    if (value != null) {
                        return value;
                    }
                }
            }
        }
        if (blockEntity != null) {
            List<ICapabilityProvider<? super BlockEntity, C, T>> list = blockEntityProviders.get(blockEntity.getType());
            if (list != null) {
                for (ICapabilityProvider<? super BlockEntity, C, T> provider : list) {
                    T value = provider.getCapability(blockEntity, context);
                    if (value != null) {
                        return value;
                    }
                }
            }
        }
        return null;
    }

    void addBlockProvider(Block block, IBlockCapabilityProvider<T, C> provider) {
        providers.computeIfAbsent(block, k -> new ArrayList<>()).add(provider);
    }

    void addBlockEntityProvider(BlockEntityType<?> type, ICapabilityProvider<? super BlockEntity, C, T> provider) {
        blockEntityProviders.computeIfAbsent(type, k -> new ArrayList<>()).add(provider);
    }

    boolean hasBlock(Block block) {
        return providers.containsKey(block);
    }
}