package mcbridge.shared.bridge;

import java.util.List;
import java.util.Map;

/**
 * 统一的模组描述符——宿主只认这个，不关心原始元数据是 fabric.mod.json 还是 mods.toml。
 *
 * 这一层存在意味着：桥接的产物不是"假装成 Forge 模组的假 jar"，
 * 而是把两种元数据归一化成同一套内部表示，再由宿主统一调度。
 */
public final class ModDescriptor {

    public final String modId;
    public final String version;
    public final String displayName;
    public final String origin;          // fabric | host
    public final String environment;     // * | client | server
    public final Map<String, List<String>> entrypoints;
    public final Map<String, String> depends;
    public final String source;          // 原始元数据文本，便于回溯

    public ModDescriptor(String modId, String version, String displayName, String origin,
                         String environment, Map<String, List<String>> entrypoints,
                         Map<String, String> depends, String source) {
        this.modId = modId;
        this.version = version;
        this.displayName = displayName;
        this.origin = origin;
        this.environment = environment;
        this.entrypoints = entrypoints;
        this.depends = depends;
        this.source = source;
    }

    @Override
    public String toString() {
        return modId + "@" + version + " (" + origin + ")";
    }
}
