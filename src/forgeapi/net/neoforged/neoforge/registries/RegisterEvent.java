package net.neoforged.neoforge.registries;

import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.neoforged.bus.api.Event;

/**
 * NeoForge 的注册窗口事件。真实构造器是包私有的，由 FML 在开放注册表时创建；
 * ModWeft 用公有构造器让 host 也能派发。
 */
public class RegisterEvent extends Event {
    private final ResourceKey<? extends Registry<?>> registryKey;
    private final Registry<?> registry;

    public RegisterEvent(ResourceKey<? extends Registry<?>> registryKey, Registry<?> registry) {
        this.registryKey = registryKey;
        this.registry = registry;
    }

    public ResourceKey<? extends Registry<?>> getRegistryKey() {
        return registryKey;
    }

    public Registry<?> getRegistry() {
        return registry;
    }

    @SuppressWarnings("unchecked")
    public <T> Registry<T> getRegistry(ResourceKey<? extends Registry<T>> key) {
        if (registry != null && key.equals(registryKey)) {
            return (Registry<T>) registry;
        }
        Registry<?> found = BuiltInRegistries.REGISTRY.getValue(key.registry());
        return (Registry<T>) found;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T> void register(ResourceKey<? extends Registry<T>> key, Identifier id,
                             Supplier<T> supplier) {
        Registry<T> target = getRegistry(key);
        if (target == null) {
            throw new IllegalStateException("registry not found: " + key.registry());
        }
        Registry.register((Registry) target, id, supplier.get());
    }

    public <T> void register(ResourceKey<? extends Registry<T>> key,
                             Consumer<RegisterHelper<T>> consumer) {
        consumer.accept(new RegisterHelper<>() {
            @Override
            public void register(Identifier id, T value) {
                Registry<T> target = getRegistry(key);
                if (target == null) {
                    throw new IllegalStateException("registry not found: " + key.registry());
                }
                Registry.register(target, id, value);
            }
        });
    }

    public interface RegisterHelper<T> {
        default void register(ResourceKey<T> key, T value) {
            register(key.identifier(), value);
        }

        void register(Identifier id, T value);
    }
}
