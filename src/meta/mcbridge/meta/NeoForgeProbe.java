package mcbridge.meta;

import java.nio.file.Path;
import java.util.jar.JarFile;

/** Standalone Phase 2 probe: FML 12.0.17 metadata / ModList without FMLLoader. */
public final class NeoForgeProbe {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: NeoForgeProbe <gameDir> <modsDir>");
            System.exit(2);
        }
        Path gameDir = Path.of(args[0]).toAbsolutePath();
        Path modsDir = Path.of(args[1]).toAbsolutePath();
        NeoForgeAdapter adapter = NeoForgeAdapter.create(gameDir);
        try {
            adapter.discover(modsDir);
            NeoForgeBridge bridge = adapter.bridge();
            System.out.println("NEOFORGE_DISCOVERY mods=" + bridge.modCount()
                    + " modlist=" + bridge.modListSize()
                    + " mixin_configs=" + bridge.mixinConfigCount()
                    + " at_rules=" + bridge.accessTransformerRules()
                    + " errors=" + bridge.errors().size());
            System.out.println("NEOFORGE_MOD_IDS " + String.join(",", bridge.modIds()));
            for (String error : bridge.errors()) {
                System.out.println("NEOFORGE_ERROR " + error);
            }
            if (args.length >= 4 && "--at".equals(args[2])) {
                String internal = args[3].replace('.', '/');
                Path gameJar = gameDir.resolve("26.3.jar");
                byte[] original;
                try (JarFile jar = new JarFile(gameJar.toFile())) {
                    var entry = jar.getJarEntry(internal + ".class");
                    if (entry == null) throw new IllegalStateException("class not in game jar: " + internal);
                    try (var in = jar.getInputStream(entry)) {
                        original = in.readAllBytes();
                    }
                }
                byte[] transformed = bridge.applyAccessTransformers(internal, original);
                Path out = Path.of("at-" + internal.replace('/', '_') + ".class");
                java.nio.file.Files.write(out, transformed);
                System.out.println("NEOFORGE_AT class=" + internal
                        + " before=" + original.length + " after=" + transformed.length
                        + " changed=" + !java.util.Arrays.equals(original, transformed)
                        + " out=" + out.toAbsolutePath());
            }
        } finally {
            adapter.close();
        }
    }
}
