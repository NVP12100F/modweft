package mcbridge.mixinsim;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 正解：一个 service，多方注册。
 *
 * 这是 Connector 的做法——不让两家各自去抢 MixinBootstrap 那个槽，
 * 而是让它们往同一张表里登记"我要往哪注什么"，由这一层统一处理。
 *
 * 统一处理带来两个天然的好处：
 *   1. 注入点只匹配一次，不存在"第二个找不到 base"的问题
 *   2. 冲突可以在注册时就被发现，而不是等到运行时字节码炸了才发现
 */
public final class UnifiedMixinService implements MixinService {

    private final Map<String, List<MixinDeclaration>> byTarget = new LinkedHashMap<>();
    private final List<String> conflicts = new ArrayList<>();
    private final List<String> applied = new ArrayList<>();

    /**
     * 登记一条声明。同一点上的第二个 REDIRECT 会被拒绝并记成冲突——
     * 真实世界对应的是"@Redirect 同一个方法只能被重定向一次"，
     * 第二个模组会在加载期直接崩，或者干脆静默失效。
     */
    public synchronized void register(MixinDeclaration decl) {
        List<MixinDeclaration> bucket =
                byTarget.computeIfAbsent(decl.target(), k -> new ArrayList<>());

        for (MixinDeclaration existing : bucket) {
            if (existing.kind() == MixinDeclaration.Kind.REDIRECT
                    && decl.kind() == MixinDeclaration.Kind.REDIRECT
                    && existing.point().equals(decl.point())) {
                conflicts.add(decl.owner() + " 与 " + existing.owner()
                        + " 在 " + decl.target() + "#" + decl.point() + " 上都是 REDIRECT");
                return;
            }
        }
        bucket.add(decl);
        applied.add("registered " + decl);
    }

    @Override
    public synchronized byte[] transform(String className, byte[] bytes) {
        List<MixinDeclaration> bucket = byTarget.get(className);
        if (bucket == null || bucket.isEmpty()) {
            return null;
        }

        List<MixinDeclaration> sorted = new ArrayList<>(bucket);
        sorted.sort(Comparator.comparingInt(MixinDeclaration::priority));

        String value = MarkerPatcher.SEED;
        for (MixinDeclaration decl : sorted) {
            value = decl.apply(value);
            applied.add(decl.owner() + "@" + decl.point() + " -> " + value);
        }
        return MarkerPatcher.inject(bytes, value);
    }

    public synchronized List<String> conflicts() {
        return new ArrayList<>(conflicts);
    }

    public synchronized List<String> applied() {
        return new ArrayList<>(applied);
    }

    public synchronized int registeredCount() {
        int n = 0;
        for (List<MixinDeclaration> bucket : byTarget.values()) {
            n += bucket.size();
        }
        return n;
    }
}
