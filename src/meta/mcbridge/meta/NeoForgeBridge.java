package mcbridge.meta;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

/** System-side contract for the embedded NeoForge FML metadata adapter. */
public interface NeoForgeBridge extends AutoCloseable {
    record MixinConfig(String modId, String config, Path jar, URLClassLoader loader) { }

    void discover(Path modsDir) throws Exception;

    int modCount();

    List<String> modIds();

    int modListSize();

    int mixinConfigCount();

    List<MixinConfig> mixinConfigs();

    int accessTransformerRules();

    java.util.List<String> errors();

    /** Apply FML AccessTransformer rules to one class; returns transformed bytes. */
    byte[] applyAccessTransformers(String className, byte[] bytes) throws Exception;

    @Override
    void close() throws Exception;
}
