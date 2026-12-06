package net.fabricmc.loader.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.ModOrigin;

/** 真 Fabric 的 ModContainer 是 interface；Sodium 用 invokeinterface 调 getMetadata。 */
public interface ModContainer {
    ModMetadata getMetadata();

    /** ModMenu 的 ModsScreen 会沿 getContainingMod() 往上找真实 jar。 */
    default Optional<ModContainer> getContainingMod() {
        return Optional.empty();
    }

    /** ModMenu 用 origin 判断 mods 文件夹；这里给一个 PATH 形状的实现。 */
    default ModOrigin getOrigin() {
        return new ModOrigin() {
            @Override
            public Kind getKind() {
                return Kind.PATH;
            }

            @Override
            public List<Path> getPaths() {
                return getRootPaths();
            }
        };
    }

    default List<Path> getRootPaths() {
        // Fabric API 的 ResourceLoaderImpl 会对这个列表取 getFirst()；不能返回空。
        // 目前桩还没有 per-mod jar 路径，先返回游戏根目录让内置资源包注册不抛异常。
        return List.of(FabricLoader.getInstance().getGameDir());
    }

    /** ModMenu 的 FabricIconHandler 用这个把图标相对路径解析成真实文件。 */
    default Path getPath(String relativePath) {
        return getRootPaths().get(0).resolve(relativePath);
    }
}
