package mcbridge.meta;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.net.URLClassLoader;

/** System-side contract for the embedded Fabric Loader adapter. */
public interface FabricBridge extends AutoCloseable {
    void discover(Path gameDir, Path modsDir, Path gameJar, List<Path> classpath) throws Exception;

    int modCount();

    List<String> modIds();

    int entrypointCount(String key);

    /** Invoke a single entrypoint for a test mod; returns the class loader name that loaded it. */
    String invokeTestEntrypoint(String modId, String key) throws Exception;

    /**
     * Run Fabric's preLaunch entrypoints after the host Mixin registry is ready
     * and before the game main class is constructed.
     */
    int invokePreLaunchEntrypoints() throws Exception;

    /**
     * Run Fabric's main entrypoints before Minecraft's constructor initialises
     * recipes/resources.  This is the order Knot uses; running them later makes
     * Fabric API modules register the same serializers twice.
     */
    int invokeMainEntrypoints() throws Exception;

    /**
     * Run Fabric's client entrypoints after the Minecraft client instance and
     * its Options exist, but before the first Sodium config access.
     */
    int invokeClientEntrypoints(Object gameInstance) throws Exception;

    String runtimeNamespace();

    /** Apply Fabric ClassTweaker/AW rules to one class; returns transformed bytes. */
    byte[] applyClassTweaks(String className, byte[] bytes) throws Exception;

    URLClassLoader gameClassLoader();

    Map<String, List<String>> mixinConfigsByMod();

    Path modPath(String modId);

    @Override
    void close() throws Exception;
}
