package mcbridge.realprobe;

import java.util.ArrayList;
import java.util.List;

/** 注入进真实 Minecraft 类里的指令最终调到这里。 */
public final class Hook {

    private static final List<String> CALLS = new ArrayList<>();

    private Hook() {}

    public static synchronized void record(String marker) {
        CALLS.add(marker);
        System.out.println("     [injected] " + marker);
    }

    public static synchronized List<String> calls() {
        return List.copyOf(CALLS);
    }

    public static synchronized void clear() {
        CALLS.clear();
    }
}
