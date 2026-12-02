package mcbridge.hostevent;

/**
 * 当前正在跑哪个模组。桥要用它给捕获到的注册记 owner。
 *
 * 真实 Connector 里这个信息来自封装 Fabric 模组的 Container 对象，
 * 这里用 ThreadLocal 复刻同样的语义：进入某个模组的入口点时压栈，退出时出栈。
 */
public final class ModContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private ModContext() {}

    public static void enter(String modId) {
        CURRENT.set(modId);
    }

    public static void exit() {
        CURRENT.remove();
    }

    public static String current() {
        return CURRENT.get();
    }
}
