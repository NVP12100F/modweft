package net.minecraftforge.registries;

import java.util.function.Supplier;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraftforge.eventbus.api.bus.BusGroup;

/** 最小 DeferredRegister：真实注册表扩展不在本轮范围内，但构造器链路要能通过。 */
public class DeferredRegister<T> {
    public static <B> DeferredRegister<B> create(ResourceKey<? extends Registry<B>> registryKey,
                                                 String modId) {
        return new DeferredRegister<>();
    }

    public void register(BusGroup group) {
    }

    public <I extends T> RegistryObject<I> register(String name, Supplier<I> supplier) {
        return new RegistryObject<>(name);
    }
}
