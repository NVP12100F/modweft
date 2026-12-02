package mcbridge.mixinsim;

/**
 * 天真的做法：一个 service 只服务自己那一份声明。
 *
 * 这就是"每家加载器各自 initWithService(自己的 service)"的形态。
 * 单独看它完全正确——问题出在它拿到的字节码可能已经被别人改过了。
 */
public final class NaiveMixinService implements MixinService {

    private final MixinDeclaration decl;
    private int applied;

    public NaiveMixinService(MixinDeclaration decl) {
        this.decl = decl;
    }

    public int appliedCount() {
        return applied;
    }

    @Override
    public byte[] transform(String className, byte[] bytes) {
        if (!decl.target().equals(className)) {
            return null;
        }
        byte[] out = MarkerPatcher.inject(bytes, decl.apply(MarkerPatcher.SEED));
        if (out == null) {
            return null;    // 注入点已经不在了：静默跳过，和真实 Mixin 一样
        }
        applied++;
        return out;
    }
}
