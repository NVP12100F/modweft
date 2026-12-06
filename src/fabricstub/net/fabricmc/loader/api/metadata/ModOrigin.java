package net.fabricmc.loader.api.metadata;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * 桩：ModMenu 的 ModsScreen 用 getOrigin().getKind()/getPaths()
 * 来找 mods 文件夹。真实 Fabric 里还有 parent mod 信息，这里保留最小形状。
 */
public interface ModOrigin {

    Kind getKind();

    List<Path> getPaths();

    default Optional<String> getParentModId() {
        return Optional.empty();
    }

    default Optional<String> getParentSubLocation() {
        return Optional.empty();
    }

    enum Kind {
        PATH,
        NESTED,
        UNKNOWN
    }
}
