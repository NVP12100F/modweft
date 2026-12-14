package net.neoforged.neoforge.capabilities;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

/**
 * 实体能力。providers 按 EntityType 索引。
 */
public final class EntityCapability<T, C> extends BaseCapability<T, C> {
    final Map<EntityType<?>, List<ICapabilityProvider<Entity, C, T>>> providers = new LinkedHashMap<>();

    private static final List<EntityCapability<?, ?>> ALL = new ArrayList<>();

    private EntityCapability(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        super(name, typeClass, contextClass);
        synchronized (ALL) {
            ALL.add(this);
        }
    }

    public static <T, C> EntityCapability<T, C> create(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        return new EntityCapability<>(name, typeClass, contextClass);
    }

    public static <T> EntityCapability<T, Void> createVoid(Identifier name, Class<T> typeClass) {
        return new EntityCapability<>(name, typeClass, Void.class);
    }

    public static <T> EntityCapability<T, net.minecraft.core.Direction> createSided(
            Identifier name, Class<T> typeClass) {
        return new EntityCapability<>(name, typeClass, net.minecraft.core.Direction.class);
    }

    public static synchronized List<EntityCapability<?, ?>> getAll() {
        return Collections.unmodifiableList(new ArrayList<>(ALL));
    }

    @SuppressWarnings("unchecked")
    public T getCapability(Entity entity, C context) {
        if (entity == null) {
            return null;
        }
        List<ICapabilityProvider<Entity, C, T>> list = providers.get(entity.getType());
        if (list == null) {
            return null;
        }
        for (ICapabilityProvider<Entity, C, T> provider : list) {
            T value = provider.getCapability(entity, context);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    void addProvider(EntityType<?> type, ICapabilityProvider<Entity, C, T> provider) {
        providers.computeIfAbsent(type, k -> new ArrayList<>()).add(provider);
    }

    boolean hasType(EntityType<?> type) {
        return providers.containsKey(type);
    }
}