package mcbridge.shared;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局唯一的转换器链 —— 这是 Connector 那套方案的地基。
 *
 * 三家加载器都假设"我能独占 Mixin 的全局 transformer"。一旦两个 loader 各自
 * 调一次 MixinBootstrap.init()，后一次会把前一次的 transformer 顶掉，先初始化的
 * 那家的 mixin 就全部静默失效。进程内共存的唯一出路是**让所有人共用同一条链**，
 * 而不是各自去抢单例。
 *
 * 这个类的作用就是把"抢单例"变成"往同一条链上追加"。
 */
public final class TransformerChain {

    private static final TransformerChain INSTANCE = new TransformerChain();

    private final List<String> owners = new ArrayList<>();
    private final List<ClassTransformer> chain = new ArrayList<>();
    private final List<String> events = new ArrayList<>();

    private TransformerChain() {
    }

    public static TransformerChain get() {
        return INSTANCE;
    }

    /** 各加载器把自己的转换器挂上来，不覆盖别人。 */
    public synchronized void add(String owner, ClassTransformer transformer) {
        owners.add(owner);
        chain.add(transformer);
    }

    public synchronized int size() {
        return chain.size();
    }

    public synchronized List<String> owners() {
        return new ArrayList<>(owners);
    }

    /** 依次应用，前一个的输出就是后一个的输入。 */
    public synchronized byte[] apply(String className, byte[] original) {
        byte[] current = original;
        for (ClassTransformer transformer : chain) {
            byte[] out = transformer.transform(className, current);
            if (out != null) {
                current = out;
            }
        }
        return current;
    }

    /** 转换器在被调用时留下痕迹，用于事后核对顺序与次数。 */
    public synchronized void note(String owner, String className, int size) {
        events.add(owner + " transformed " + className + " (" + size + " bytes)");
    }

    public synchronized List<String> events() {
        return new ArrayList<>(events);
    }
}
