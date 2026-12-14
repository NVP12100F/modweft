package net.neoforged.neoforge.capabilities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 物品能力。查询走 {@code stack.getItem()}，与真实实现一致。
 */
public final class ItemCapability<T, C> extends BaseCapability<T, C> {
    final Map<Item, List<ICapabilityProvider<ItemStack, C, T>>> providers = new LinkedHashMap<>();

    private static final List<ItemCapability<?, ?>> ALL = new ArrayList<>();

    private ItemCapability(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        super(name, typeClass, contextClass);
        synchronized (ALL) {
            ALL.add(this);
        }
    }

    public static <T, C> ItemCapability<T, C> create(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        return new ItemCapability<>(name, typeClass, contextClass);
    }

    public static <T> ItemCapability<T, Void> createVoid(Identifier name, Class<T> typeClass) {
        return new ItemCapability<>(name, typeClass, Void.class);
    }

    public static synchronized List<ItemCapability<?, ?>> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(ALL));
    }

    public T getCapability(ItemStack stack, C context) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        List<ICapabilityProvider<ItemStack, C, T>> list = providers.get(stack.getItem());
        if (list == null) {
            return null;
        }
        for (ICapabilityProvider<ItemStack, C, T> provider : list) {
            T value = provider.getCapability(stack, context);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    void addProvider(Item item, ICapabilityProvider<ItemStack, C, T> provider) {
        providers.computeIfAbsent(item, k -> new ArrayList<>()).add(provider);
    }

    boolean hasItem(Item item) {
        return providers.containsKey(item);
    }
}