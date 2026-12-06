package net.fabricmc.loader.api.metadata;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import net.fabricmc.loader.api.Version;

/** 真 Fabric 的 ModMetadata 在 .metadata 子包；Sodium 的 invokeinterface 按这个描述符找。 */
public interface ModMetadata {
    String getId();

    String getName();

    Version getVersion();

    default String getDescription() {
        return "";
    }

    default Collection<Person> getAuthors() {
        return List.of();
    }

    default Collection<Person> getContributors() {
        return List.of();
    }

    default ContactInformation getContact() {
        return ContactInformation.EMPTY;
    }

    default Collection<String> getLicense() {
        return List.of();
    }

    default Optional<String> getIconPath(int size) {
        return Optional.empty();
    }

    default boolean containsCustomValue(String key) {
        return false;
    }

    default CustomValue getCustomValue(String key) {
        return null;
    }

    default Collection<String> getProvides() {
        return List.of();
    }

    default ModEnvironment getEnvironment() {
        return ModEnvironment.UNIVERSAL;
    }

    /** Fabric 的 "type"（fabric / builtin / ...）；ModMenu 只用于展示。 */
    default String getType() {
        return "fabric";
    }
}
