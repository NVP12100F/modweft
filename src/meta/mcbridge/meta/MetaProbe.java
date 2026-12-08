package mcbridge.meta;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;

/**
 * Standalone Phase 1 probe: run the embedded Fabric Loader discovery without
 * starting Minecraft and without Knot.
 *
 * <pre>
 * java -cp mcbridge-meta.jar:mcbridge-fabric-adapter.jar \
 *      -Dmcbridge.adapter.jar=... mcbridge.meta.MetaProbe \
 *      &lt;gameDir&gt; &lt;modsDir&gt; &lt;gameJar&gt;
 * </pre>
 */
public final class MetaProbe {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: MetaProbe <gameDir> <modsDir> <gameJar> [--entrypoint modId]");
            System.exit(2);
        }
        Path gameDir = Path.of(args[0]).toAbsolutePath();
        Path modsDir = Path.of(args[1]).toAbsolutePath();
        Path gameJar = Path.of(args[2]).toAbsolutePath();

        List<Path> classpath = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            if (!entry.isBlank()) classpath.add(Path.of(entry).toAbsolutePath());
        }

        FabricAdapter adapter = FabricAdapter.create(gameDir);
        try {
            adapter.discover(gameDir, modsDir, gameJar, classpath);
            FabricBridge bridge = adapter.bridge();
            System.out.println("FABRIC_DISCOVERY mods=" + bridge.modCount()
                    + " namespace=" + bridge.runtimeNamespace()
                    + " main_entrypoints=" + bridge.entrypointCount("main")
                    + " client_entrypoints=" + bridge.entrypointCount("client"));
            System.out.println("FABRIC_MOD_IDS " + String.join(",", bridge.modIds()));
            if (args.length >= 5 && "--entrypoint".equals(args[3])) {
                String loader = bridge.invokeTestEntrypoint(args[4], "main");
                System.out.println("FABRIC_ENTRYPOINT mod=" + args[4] + " loader=" + loader);
            }
            if (args.length >= 5 && "--aw".equals(args[3])) {
                String internal = args[4].replace('.', '/');
                byte[] original;
                try (JarFile jar = new JarFile(gameJar.toFile())) {
                    var entry = jar.getJarEntry(internal + ".class");
                    if (entry == null) throw new IllegalStateException("class not in game jar: " + internal);
                    try (var in = jar.getInputStream(entry)) {
                        original = in.readAllBytes();
                    }
                }
                byte[] transformed = bridge.applyClassTweaks(internal, original);
                Path out = Path.of("aw-" + internal.replace('/', '_') + ".class");
                java.nio.file.Files.write(out, transformed);
                System.out.println("FABRIC_AW class=" + internal
                        + " before=" + original.length + " after=" + transformed.length
                        + " changed=" + !java.util.Arrays.equals(original, transformed)
                        + " out=" + out.toAbsolutePath());
            }
        } finally {
            adapter.close();
        }
    }
}
