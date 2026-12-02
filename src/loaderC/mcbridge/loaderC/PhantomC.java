package mcbridge.loaderC;

import mcbridge.shared.ClassTransformer;
import mcbridge.shared.TransformerChain;

/** NeoForge 一侧的转换器。 */
public final class PhantomC implements ClassTransformer {

    @Override
    public byte[] transform(String className, byte[] original) {
        TransformerChain.get().note("NeoForge", className, original.length);
        return original;
    }
}
