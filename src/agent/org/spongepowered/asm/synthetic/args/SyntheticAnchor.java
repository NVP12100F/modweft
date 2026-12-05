package org.spongepowered.asm.synthetic.args;

import java.lang.invoke.MethodHandles;

/**
 * 这个类被 agent 的 app classloader 加载，只用来给 Mixin 生成的
 * org.spongepowered.asm.synthetic.args.Args$N 提供一个同包、同 loader 的
 * Lookup.defineClass 锚点。
 */
public final class SyntheticAnchor {
    private SyntheticAnchor() {
    }

    public static Class<?> define(String name, byte[] bytes) throws Throwable {
        return MethodHandles.lookup().defineClass(bytes);
    }
}
