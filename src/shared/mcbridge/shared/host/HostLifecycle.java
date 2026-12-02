package mcbridge.shared.host;

import java.util.ArrayList;
import java.util.List;

/**
 * 宿主生命周期派发。
 *
 * 真实 Forge/NeoForge 会在 common setup 阶段并行派发 FMLCommonSetupEvent，
 * 每个 ModContainer 自己去调入口。这里用顺序派发简化，但保留了
 * "事件名 + 容器列表"这个结构，因为桥接的关键正是把 Fabric 的
 * ModInitializer 映射到宿主的某个具体事件上。
 */
public final class HostLifecycle {

    private final List<HostModContainer> containers = new ArrayList<>();
    private final List<String> firedEvents = new ArrayList<>();

    public void register(HostModContainer container) {
        containers.add(container);
    }

    public List<HostModContainer> mods() {
        return new ArrayList<>(containers);
    }

    /** 对应 NeoForge 的 common setup 阶段。 */
    public void fireCommonSetup() throws Exception {
        firedEvents.add("commonSetup");
        for (HostModContainer container : containers) {
            container.invokeEntrypoint("main");
        }
    }

    public List<String> firedEvents() {
        return new ArrayList<>(firedEvents);
    }
}
