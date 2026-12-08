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

    String runtimeNamespace();

    /** Apply Fabric ClassTweaker/AW rules to one class; returns transformed bytes. */
    byte[] applyClassTweaks(String className, byte[] bytes) throws Exception;

    URLClassLoader gameClassLoader();

    Map<String, List<String>> mixinConfigsByMod();

    Path modPath(String modId);

    @Override
    void close() throws Exception;
}
