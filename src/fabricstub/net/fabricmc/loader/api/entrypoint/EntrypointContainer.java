package net.fabricmc.loader.api.entrypoint;

import net.fabricmc.loader.api.ModContainer;

/** 真 Fabric 的入口容器；Sodium 只用 getProvider() 读元数据。 */
public interface EntrypointContainer<T> {
    T getEntrypoint();

    ModContainer getProvider();
}
