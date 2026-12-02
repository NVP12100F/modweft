package mcbridge.mixinsim;

import java.util.ArrayList;
import java.util.List;

/**
 * 扮演 Mixin 的 MixinBootstrap / MixinEnvironment。
 *
 * 它是一个**进程级单例**：存的是"当前生效的那一个 service"。
 * 谁能调 init()，谁就能把槽占住，后到的顶掉先到的——而且不报错。
 *
 * 这就是两家加载器不能各调一次 init() 的根本原因：
 * 先跑的那家服务不是"没生效"，是根本再也收不到任何字节码了。
 */
public final class MixinBootstrap {

    private static MixinService service;
    private static final List<String> initLog = new ArrayList<>();

    private MixinBootstrap() {
    }

    public static synchronized void init(String owner, MixinService s) {
        service = s;              // 直接覆盖，不排队、不合并、不警告
        initLog.add(owner);
    }

    public static synchronized MixinService service() {
        return service;
    }

    public static synchronized int initCount() {
        return initLog.size();
    }

    public static synchronized List<String> initLog() {
        return new ArrayList<>(initLog);
    }
}
