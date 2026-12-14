package net.neoforged.neoforge.capabilities;

import net.minecraft.resources.Identifier;

/**
 * NeoForge 能力系统的基类。真实实现里 id 是注册名，typeClass/contextClass 用于运行时校验；
 * ModWeft 保留同样的形状，方便模组按原样取 name() / typeClass() / contextClass()。
 */
public abstract class BaseCapability<T, C> {
    private final Identifier name;
    private final Class<T> typeClass;
    private final Class<C> contextClass;

    protected BaseCapability(Identifier name, Class<T> typeClass, Class<C> contextClass) {
        this.name = name;
        this.typeClass = typeClass;
        this.contextClass = contextClass;
    }

    public final Identifier name() {
        return name;
    }

    public final Class<T> typeClass() {
        return typeClass;
    }

    public final Class<C> contextClass() {
        return contextClass;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "[" + name + "]";
    }
}