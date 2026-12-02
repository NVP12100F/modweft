package mcbridge.loaderA;

import mcbridge.shared.ClassTransformer;
import mcbridge.shared.TransformerChain;

/**
 * Forge 一侧的转换器。现实中对应 Forge 的 mixin 配置。
 *
 * 这里故意只记录、不改字节：目的是先证明"链能同时容纳三方"，
 * 而不是假装已经实现了真实的补丁叠加。
 */
public final class PhantomA implements ClassTransformer {

    @Override
    public byte[] transform(String className, byte[] original) {
        TransformerChain.get().note("Forge", className, original.length);
        return original;
    }
}
