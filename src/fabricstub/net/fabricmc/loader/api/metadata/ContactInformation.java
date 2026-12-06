package net.fabricmc.loader.api.metadata;

import java.util.Optional;

/** 桩：Fabric 的 ContactInformation；ModMenu 只读几个键。 */
public interface ContactInformation {

    ContactInformation EMPTY = key -> Optional.empty();

    Optional<String> get(String key);
}
