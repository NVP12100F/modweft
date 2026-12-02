package mcbridge.loaderB;

import mcbridge.shared.ClassTransformer;
import mcbridge.shared.TransformerChain;

/** Fabric 一侧的转换器，现实中对应 Fabric 的 mixin 配置。 */
public final class PhantomB implements ClassTransformer {

    @Override
    public byte[] transform(String className, byte[] original) {
        TransformerChain.get().note("Fabric", className, original.length);
        return original;
    }
}
