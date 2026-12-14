package net.neoforged.neoforge.capabilities;

/**
 * 模组侧的能力提供者。<O> 是被查询的对象（ItemStack、BlockEntity 实体子类等），
 * C 是上下文（一般是 Direction 或 Void）。
 */
public interface ICapabilityProvider<O, C, T> {
    T getCapability(O object, C context);
}