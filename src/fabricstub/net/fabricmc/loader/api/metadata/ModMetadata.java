package net.fabricmc.loader.api.metadata;

import net.fabricmc.loader.api.Version;

/** 真 Fabric 的 ModMetadata 在 .metadata 子包；Sodium 的 invokeinterface 按这个描述符找。 */
public interface ModMetadata {
    String getId();

    String getName();

    Version getVersion();
}
