package mcbridge.regbridge;

import java.util.ArrayList;
import java.util.List;
import mcbridge.hostevent.ModContext;
import mcbridge.hostevent.RegistryGate;

/**
 * 注册的暂存区。
 *
 * 两边的要求是直接对立的：
 *   Fabric   —— onInitialize 里随时能注册，注册立即生效
 *   NeoForge —— 注册只在 RegisterEvent 的回调里有窗口，窗口一关立刻冻结
 *
 * 桥不能改任何一边，只能在中间把 Fabric 的注册调用"收下来"，
 * 等窗口开了再一次性灌进宿主注册表。这就是全部的工作量。
 *
 * 代价写在 capture() 的两个分支里：
 *   · 窗口已冻结 —— 迟到的注册只能拒绝，不能静默吞（静默吞会变成"模组装了但没效果"）
 *   · 窗口还没开 —— 暂时收下，模组自己以为成功了
 */
public final class RegistryBridge {

    public record Pending(String registry, String id, String owner, Object value) {}

    private static RegistryBridge active;

    private final RegistryGate gate;
    private final List<Pending> pending = new ArrayList<>();
    private final List<String> rejected = new ArrayList<>();
    private int flushed;

    private RegistryBridge(RegistryGate gate) {
        this.gate = gate;
    }

    public static RegistryBridge activate(RegistryGate gate) {
        active = new RegistryBridge(gate);
        return active;
    }

    public static RegistryBridge active() {
        RegistryBridge b = active;
        if (b == null) {
            throw new IllegalStateException("没有激活的注册桥");
        }
        return b;
    }

    public void capture(String registry, String id, Object value) {
        String owner = ModContext.current();
        if (owner == null) {
            owner = "unknown";
        }
        if (gate.isFrozen()) {
            rejected.add(id);
            throw new IllegalStateException("注册窗口已关闭，拒绝 " + id + "（来自 " + owner + "）");
        }
        pending.add(new Pending(registry, id, owner, value));
    }

    /** 把待注册区一次灌进宿主注册表，返回灌进去的条数（含撞名被挡的那条）。 */
    public int flush() {
        int n = 0;
        for (Pending p : pending) {
            gate.put(p.registry(), p.id(), p.owner());
            n++;
        }
        pending.clear();
        flushed += n;
        return n;
    }

    public Object lookup(String registry, String id) {
        return gate.owner(id);
    }

    public List<Pending> pending() {
        return List.copyOf(pending);
    }

    public List<String> rejected() {
        return List.copyOf(rejected);
    }

    public int flushed() {
        return flushed;
    }

    public RegistryGate gate() {
        return gate;
    }
}
