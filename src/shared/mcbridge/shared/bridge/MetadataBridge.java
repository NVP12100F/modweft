package mcbridge.shared.bridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * fabric.mod.json -> 宿主元数据。
 *
 * 三件事：
 *   1. 归一化成 ModDescriptor
 *   2. 生成一份宿主可读的 mods.toml 文本（Connector 真的要写这个）
 *   3. 依赖体检：Fabric 模组依赖的东西宿主不一定有
 *
 * 第 3 点是最容易被低估的地方。Fabric 模组大量依赖 fabric-api，
 * 而宿主上根本没有这个 mod。桥接层必须能明确告诉用户"缺哪个、缺了会怎样"，
 * 而不是让游戏在启动时才崩。
 */
public final class MetadataBridge {

    /** 宿主或平台自身提供、不需要另装模组的依赖。 */
    private static final Set<String> PLATFORM_PROVIDED = Set.of(
            "minecraft", "fabricloader", "fabric", "forge", "neoforge", "javafml", "java");

    private MetadataBridge() {
    }

    public static ModDescriptor fromFabric(FabricModJson json) {
        if (json.id == null || json.id.isEmpty()) {
            throw new IllegalArgumentException("fabric.mod.json 缺少 id 字段");
        }
        return new ModDescriptor(
                json.id,
                json.version,
                json.name == null || json.name.isEmpty() ? json.id : json.name,
                "fabric",
                json.environment == null ? "*" : json.environment,
                new LinkedHashMap<>(json.entrypoints),
                new LinkedHashMap<>(json.depends),
                json.raw);
    }

    /**
     * 生成宿主的 mods.toml 文本。
     *
     * 这里刻意保留 origin = fabric 的注释标记：桥接过的模组必须在元数据里可追溯，
     * 否则出问题时无法区分"真 Forge 模组崩了"还是"桥接坏掉的 Fabric 模组"。
     */
    public static String toHostModsToml(ModDescriptor descriptor) {
        StringBuilder sb = new StringBuilder();
        sb.append("modLoader=\"javafml\"\n");
        sb.append("loaderVersion=\"[1,)\"\n");
        sb.append("license=\"\"\n");
        sb.append("# bridged from fabric.mod.json by CrossLoader\n");
        sb.append("# origin = ").append(descriptor.origin).append("\n");
        sb.append("[[mods]]\n");
        sb.append("modId=\"").append(descriptor.modId).append("\"\n");
        sb.append("version=\"").append(descriptor.version).append("\"\n");
        sb.append("displayName=\"").append(descriptor.displayName).append("\"\n");

        for (Map.Entry<String, String> dep : descriptor.depends.entrySet()) {
            sb.append("[[dependencies.").append(descriptor.modId).append("]]\n");
            sb.append("modId=\"").append(dep.getKey()).append("\"\n");
            sb.append("type=\"required\"\n");
            sb.append("versionRange=\"").append(dep.getValue()).append("\"\n");
        }
        return sb.toString();
    }

    /**
     * 依赖体检。provided 是当前宿主实际能提供的 modid 集合。
     */
    public static List<ModIssue> validate(ModDescriptor descriptor, Set<String> provided) {
        List<ModIssue> issues = new ArrayList<>();
        Set<String> all = new LinkedHashSet<>(provided);
        all.addAll(PLATFORM_PROVIDED);

        for (Map.Entry<String, String> dep : descriptor.depends.entrySet()) {
            String modId = dep.getKey();
            if (all.contains(modId)) {
                continue;
            }
            if ("fabric-api".equals(modId) || modId.startsWith("fabric-api")) {
                issues.add(new ModIssue("error", "missing-fabric-api",
                        descriptor.modId + " 依赖 " + modId
                                + "，宿主没有等价实现。这类模组需要 Connector 提供的 fabric-api 移植版，"
                                + "否则会在注册阶段抛 NoClassDefFoundError。"));
                continue;
            }
            issues.add(new ModIssue("warn", "missing-dependency",
                    descriptor.modId + " 依赖 " + modId + " (" + dep.getValue()
                            + ")，当前宿主未提供"));
        }

        if (descriptor.entrypoints.isEmpty()) {
            issues.add(new ModIssue("warn", "no-entrypoint",
                    descriptor.modId + " 没有任何 entrypoint，桥接后不会执行任何代码"));
        } else if (!descriptor.entrypoints.containsKey("main")
                && !descriptor.entrypoints.containsKey("client")) {
            issues.add(new ModIssue("warn", "unusual-entrypoint",
                    descriptor.modId + " 只有非常规 entrypoint: " + descriptor.entrypoints.keySet()));
        }

        if ("client".equals(descriptor.environment)) {
            issues.add(new ModIssue("info", "client-only",
                    descriptor.modId + " 声明为客户端专用，服务端桥接时应跳过"));
        }
        return issues;
    }
}
