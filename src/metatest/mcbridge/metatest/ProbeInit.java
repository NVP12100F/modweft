package mcbridge.metatest;

import java.nio.file.Files;
import java.nio.file.Path;

import net.fabricmc.api.ModInitializer;

/**
 * Phase 1 entrypoint probe.  It deliberately touches no Minecraft class, so
 * success proves EntrypointStorage + GameClassLoader wiring rather than game
 * initialization.
 */
public final class ProbeInit implements ModInitializer {
    @Override
    public void onInitialize() {
        try {
            String out = System.getProperty("mcbridge.meta.test.out", "meta-entrypoint.txt");
            Files.writeString(Path.of(out), "metatest entrypoint ok\n");
            System.out.println("META_TEST_ENTRYPOINT loader=" + getClass().getClassLoader());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
