package mcbridge.hostevent;

import java.util.ArrayList;
import java.util.List;

/** 宿主一次启动的完整流水，按发生顺序记一笔。 */
public final class LifecycleLog {

    private static final List<String> ENTRIES = new ArrayList<>();

    private LifecycleLog() {}

    public static synchronized void add(String entry) {
        ENTRIES.add(entry);
    }

    public static synchronized List<String> entries() {
        return List.copyOf(ENTRIES);
    }

    public static synchronized void clear() {
        ENTRIES.clear();
    }
}
