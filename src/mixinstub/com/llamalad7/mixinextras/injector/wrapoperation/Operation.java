package com.llamalad7.mixinextras.injector.wrapoperation;

/**
 * MixinExtras {@code @WrapOperation} 的回调句柄。
 *
 * <p>真正的 MixinExtras 会在运行时把原调用包装成一个 Operation 实例；本加载器
 * 目前还不执行 {@code @WrapOperation}，但必须提供这个类型，否则反射枚举
 * mixin 类的方法时会因为解析方法参数类型而抛 ClassNotFoundException，
 * 连带把同一个类里正常工作的 {@code @Redirect} 也一起拖崩。</p>
 */
public interface Operation<T> {
    T call(Object... args);
}
