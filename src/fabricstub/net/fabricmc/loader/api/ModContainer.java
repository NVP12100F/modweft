package net.fabricmc.loader.api;

import java.nio.file.Path;
import java.util.List;
import net.fabricmc.loader.api.metadata.ModMetadata;

/** 真 Fabric 的 ModContainer 是 interface；Sodium 用 invokeinterface 调 getMetadata。 */
public interface ModContainer {
    ModMetadata getMetadata();

    default List<Path> getRootPaths() {
        // Fabric API 的 ResourceLoaderImpl 会对这个列表取 getFirst()；不能返回空。
        // 目前桩还没有 per-mod jar 路径，先返回游戏根目录让内置资源包注册不抛异常。
        return List.of(FabricLoader.getInstance().getGameDir());
    }
}
