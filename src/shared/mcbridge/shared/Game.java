package mcbridge.shared;

import java.util.ArrayList;
import java.util.List;

/**
 * 扮演 Minecraft 里那份"整个进程只能存在一个"的类。
 *
 * 关键点：它不是随便被谁定义的。它必须由 {@link GameClassLoader} 定义，
 * 而且所有加载器命名空间看到的都必须是**同一个 Class 对象**——否则
 * 两家模组拿到的静态状态是两份，注册表互相看不见，等于没共存。
 */
public final class Game {

    private static Game instance;

    private final List<String> registry = new ArrayList<>();
    private final List<String> trace = new ArrayList<>();

    private Game() {
    }

    public static synchronized Game get() {
        if (instance == null) {
            instance = new Game();
        }
        return instance;
    }

    /** 模组通过这里往共享游戏状态里登记内容。 */
    public synchronized void register(String owner, String item) {
        registry.add(owner + " -> " + item);
        trace.add("register(" + owner + ")");
    }

    public synchronized List<String> registry() {
        return new ArrayList<>(registry);
    }

    public synchronized List<String> trace() {
        return new ArrayList<>(trace);
    }

    /** 模拟一个会被转换器插桩的游戏方法。 */
    public long tick(long value) {
        return value + 1;
    }

    /**
     * 给 mixin 实验准备的注入点。
     *
     * 返回值就是一个字符串常量，补丁不插字节码指令，而是替换这个常量——
     * 这样"注入有没有生效、几家生效、按什么顺序排"全都能从返回值里直接读出来，
     * 不用去反编译。
     */
    public String stamp() {
        return "base";
    }

    /** 带分支的方法：用来验证注入后 StackMapTable 的偏移有没有修对。 */
    public String choose(boolean flag) {
        if (flag) {
            return "yes";
        }
        return "no";
    }

    /**
     * 注入指令的落点。
     *
     * 实验 10 往 stamp() / tick() / choose() 的 HEAD 插的就是
     * {@code invokestatic Game.record(Ljava/lang/String;)V}——
     * 所以只要某个方法执行过，这里就会多一条记录，而且返回值一点没变。
     */
    public static synchronized void record(String marker) {
        injections.add(marker);
    }

    public static synchronized List<String> injections() {
        return new ArrayList<>(injections);
    }

    private static final List<String> injections = new ArrayList<>();
}
