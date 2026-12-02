package mcbridge.hostevent;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 宿主注册表：只在 open() 与 close() 之间接受写入，close() 之后冻结。
 *
 * 两条宿主规则，和 Fabric 的脾气完全不同：
 *   1. 窗口外写入 —— 直接报错，不是静默忽略
 *   2. 同一个 ID 注册两次 —— NeoForge 里是启动期崩，所以这里记下冲突并保留先注册的那个
 */
public final class RegistryGate {

    public record Entry(String registry, String id, String owner) {}

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Set<String> conflicts = new LinkedHashSet<>();
    private boolean open;
    private boolean frozen;

    public void open() {
        open = true;
    }

    public void close() {
        open = false;
        frozen = true;
    }

    public boolean isOpen() {
        return open;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public void put(String registry, String id, String owner) {
        if (!open) {
            throw new IllegalStateException("注册窗口未开启: " + id);
        }
        String key = key(registry, id);
        if (entries.containsKey(key)) {
            conflicts.add(id);
            return;
        }
        entries.put(key, new Entry(registry, id, owner));
    }

    public Entry entry(String id) {
        for (Entry e : entries.values()) {
            if (e.id().equals(id)) {
                return e;
            }
        }
        return null;
    }

    public String owner(String id) {
        Entry e = entry(id);
        return e == null ? null : e.owner();
    }

    public int size() {
        return entries.size();
    }

    public Set<String> conflicts() {
        return Set.copyOf(conflicts);
    }

    public List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    private static String key(String registry, String id) {
        return registry + "/" + id;
    }
}
