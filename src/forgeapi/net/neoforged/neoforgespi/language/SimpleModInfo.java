package net.neoforged.neoforgespi.language;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.maven.artifact.versioning.ArtifactVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

/** 载入器自己造的一份 IModInfo，给 ModList / ModContainer 用。 */
public final class SimpleModInfo implements IModInfo {
    private final String modId;
    private final String displayName;
    private final String description;
    private final ArtifactVersion version;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public SimpleModInfo(String modId, String displayName, String version) {
        this(modId, displayName, "", version);
    }

    public SimpleModInfo(String modId, String displayName, String description, String version) {
        this.modId = modId;
        this.displayName = displayName == null ? modId : displayName;
        this.description = description == null ? "" : description;
        this.version = new DefaultArtifactVersion(version == null || version.isEmpty() ? "0" : version);
    }

    @Override
    public String getModId() {
        return modId;
    }

    @Override
    public String getDisplayName() {
        return displayName;
    }

    @Override
    public String getDescription() {
        return description;
    }

    @Override
    public ArtifactVersion getVersion() {
        return version;
    }

    @Override
    public String getNamespace() {
        return modId;
    }

    @Override
    public Map<String, Object> getModProperties() {
        return Collections.unmodifiableMap(properties);
    }
}