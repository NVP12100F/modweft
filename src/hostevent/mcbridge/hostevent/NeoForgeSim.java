package mcbridge.hostevent;

import java.util.ArrayList;
import java.util.List;
import mcbridge.shared.fabric.ModInitializer;

/**
 * 宿主的一次完整启动。
 *
 * 顺序是这样的，注意第 2 步的位置：
 *   1. construct   —— 所有模组的 @Mod 类被实例化
 *   2. onInitialize —— 连接器在此处插入 Fabric 的入口点
 *   3. open-registry / RegisterEvent —— 注册窗口才打开
 *   4. registry-frozen —— 窗口一关再也不开
 *   5. common-setup / load-complete
 *
 * 第 2 步在第 3 步之前，这就是整个麻烦的根源：Fabric 模组在毫无窗口的时候被要求注册。
 */
public final class NeoForgeSim {

    public record ModSpec(String modId, String mainClass) {}

    private final RegistryGate gate = new RegistryGate();
    private final List<String> constructed = new ArrayList<>();
    private final List<String> initialized = new ArrayList<>();
    private Runnable registerHook;

    public RegistryGate gate() {
        return gate;
    }

    public void onRegister(Runnable hook) {
        this.registerHook = hook;
    }

    public List<String> constructed() {
        return List.copyOf(constructed);
    }

    public List<String> initialized() {
        return List.copyOf(initialized);
    }

    public void load(List<ModSpec> specs, ClassLoader modLoader) throws Exception {
        List<Object> instances = new ArrayList<>();

        for (ModSpec spec : specs) {
            LifecycleLog.add("construct " + spec.modId());
            Object mod = Class.forName(spec.mainClass(), true, modLoader)
                    .getConstructor()
                    .newInstance();
            instances.add(mod);
            constructed.add(spec.modId());
        }

        for (int i = 0; i < specs.size(); i++) {
            ModSpec spec = specs.get(i);
            ModContext.enter(spec.modId());
            LifecycleLog.add("onInitialize " + spec.modId());
            try {
                ((ModInitializer) instances.get(i)).onInitialize();
            } finally {
                ModContext.exit();
            }
            initialized.add(spec.modId());
        }

        LifecycleLog.add("open-registry");
        gate.open();
        if (registerHook != null) {
            registerHook.run();
        }
        LifecycleLog.add("registry-frozen");
        gate.close();

        LifecycleLog.add("common-setup");
        LifecycleLog.add("load-complete");
    }
}
