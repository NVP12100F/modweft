package mcbridge.shared;

/**
 * 扮演 Mixin 的 {@code IMixinTransformer}：拿到目标类的原始字节码，返回改写后的字节码。
 *
 * 现实里 Fabric 用 MixinServiceKnot，Forge/NeoForge 用 MixinServiceModLauncher，
 * 两家都想要"全局唯一的那个 transformer"。这里把它抽象成一条链，
 * 用来验证：多个来源的转换器能不能叠在同一份字节码上。
 */
public interface ClassTransformer {

    /** 返回 null 表示不处理，保留上一环节的结果。 */
    byte[] transform(String className, byte[] original);
}
