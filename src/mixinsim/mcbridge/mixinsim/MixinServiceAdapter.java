package mcbridge.mixinsim;

import mcbridge.shared.ClassTransformer;

/**
 * 把 MixinBootstrap 那个槽接到转换链上的桥。
 *
 * 注意它本身是**无状态**的：真正干活的是槽里那个 service。
 * 所以"第二次 init 顶掉第一次"这件事，不是桥的问题，是槽的问题——
 * 桥还在链上，只是它指向的人换了。真实 Mixin 就是这个结构。
 */
public final class MixinServiceAdapter implements ClassTransformer {

    private final MixinService fixed;

    /** 跟随全局槽（真实的用法）。 */
    public MixinServiceAdapter() {
        this.fixed = null;
    }

    /** 固定指向某个 service（实验里用来演示"两个都挂上、第二个找不到注入点"）。 */
    public MixinServiceAdapter(MixinService fixed) {
        this.fixed = fixed;
    }

    @Override
    public byte[] transform(String className, byte[] original) {
        MixinService s = fixed != null ? fixed : MixinBootstrap.service();
        return s == null ? null : s.transform(className, original);
    }
}
