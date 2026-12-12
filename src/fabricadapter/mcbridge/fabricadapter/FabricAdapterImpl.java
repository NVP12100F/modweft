package mcbridge.fabricadapter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Manifest;

import mcbridge.meta.FabricBridge;
import mcbridge.meta.GameClassLoader;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;

/**
 * Embedded Fabric Loader adapter.
 *
 * <p>This class is loaded by a child loader that contains only Fabric Loader
 * and this adapter.  It deliberately never constructs Knot and never calls
 * FabricMixinBootstrap: the neutral host owns Mixin and the game transformer.
 */
public final class FabricAdapterImpl implements FabricBridge {
    private FabricLoaderImpl loader;
    private GameClassLoader gameLoader;
    private Path gameDir;
    private String runtimeNamespace = "official";
    private final Map<String, Path> nestedPaths = new HashMap<>();

    @Override
    public void discover(Path gameDir, Path modsDir, Path gameJar, List<Path> classpath) throws Exception {
        this.gameDir = gameDir;
        gameLoader = new GameClassLoader(new java.net.URL[0], getClass().getClassLoader());

        AdapterLauncher launcher = new AdapterLauncher(gameLoader, gameDir, gameJar, classpath);
        FabricLauncherBase.setLauncher(launcher);

        Path fabricMods = filterFabricOnly(modsDir);
        System.setProperty("fabric.modsFolder", fabricMods.toAbsolutePath().toString());
        System.setProperty("fabric.gameJarPath", gameJar.toAbsolutePath().toString());

        loader = FabricLoaderImpl.INSTANCE;
        loader.setGameProvider(new AdapterGameProvider(gameDir, gameJar));

        loader.load();
        // Fabric API is a fat jar whose real modules are nested jars.  A plain
        // URLClassLoader cannot read nested entries, so materialize those
        // module jars and put them on the game loader before Mixin class
        // resolution starts.
        for (ModContainer mod : loader.getAllMods()) {
            if (!"fabric".equals(mod.getMetadata().getType())) continue;
            Path path = modPath(mod.getMetadata().getId());
            if (path != null) gameLoader.addPath(path);
        }
        System.out.println("[meta] fabric gameLoader urls=" + gameLoader.getURLs().length
                + " sodium=" + (gameLoader.findResource(
                        "net/caffeinemc/mods/sodium/client/render/chunk/RenderSection.class") != null)
                + " attachment=" + (gameLoader.findResource(
                        "net/fabricmc/fabric/impl/attachment/GlobalAttachmentsImpl.class") != null));
        loader.loadClassTweakers();
        loader.freeze();
        loader.prepareModInit(gameDir, null);

        runtimeNamespace = launcher.getMappingConfiguration().getRuntimeNamespace();
    }

    /**
     * A merged Fabric+NeoForge jar must be owned by exactly one adapter.  FML
     * owns jars that carry {@code META-INF/neoforge.mods.toml}; giving the same
     * jar to Fabric Loader would duplicate its mod id and make it resolve the
     * Fabric-only mixin configs that merged jars often do not contain.
     */
    private static Path filterFabricOnly(Path modsDir) throws IOException {
        Path out = Files.createTempDirectory("mcbridge-fabric-mods");
        try (var stream = Files.list(modsDir)) {
            for (Path jar : stream.filter(p -> p.getFileName().toString().endsWith(".jar")).toList()) {
                if (hasEntry(jar, "META-INF/neoforge.mods.toml")) continue;
                Files.copy(jar, out.resolve(jar.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return out;
    }

    private static boolean hasEntry(Path jar, String name) {
        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jar.toFile())) {
            return jf.getEntry(name) != null;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public int modCount() {
        return (int) modIds().size();
    }

    @Override
    public List<String> modIds() {
        List<String> ids = new ArrayList<>();
        for (ModContainer mod : loader.getAllMods()) {
            if ("fabric".equals(mod.getMetadata().getType())) {
                ids.add(mod.getMetadata().getId());
            }
        }
        ids.sort(String::compareTo);
        return ids;
    }

    @Override
    public int entrypointCount(String key) {
        return loader.getEntrypointContainers(key, Object.class).size();
    }

    @Override
    public String invokeTestEntrypoint(String modId, String key) throws Exception {
        for (EntrypointContainer<ModInitializer> container
                : loader.getEntrypointContainers(key, ModInitializer.class)) {
            if (!modId.equals(container.getProvider().getMetadata().getId())) continue;
            ModInitializer entrypoint = container.getEntrypoint();
            entrypoint.onInitialize();
            return entrypoint.getClass().getClassLoader().toString();
        }
        throw new IllegalStateException("entrypoint " + key + " not found for " + modId);
    }

    @Override
    public int invokePreLaunchEntrypoints() {
        int[] count = {0};
        loader.invokeEntrypoints("preLaunch", PreLaunchEntrypoint.class, entrypoint -> {
            count[0]++;
            entrypoint.onPreLaunch();
        });
        return count[0];
    }

    @Override
    public int invokeMainEntrypoints() {
        loader.prepareModInit(gameDir, null);
        int[] count = {0};
        loader.invokeEntrypoints("main", ModInitializer.class, entrypoint -> {
            count[0]++;
            entrypoint.onInitialize();
        });
        return count[0];
    }

    @Override
    public int invokeClientEntrypoints(Object gameInstance) {
        loader.prepareModInit(gameDir, gameInstance);
        int[] count = {0};
        loader.invokeEntrypoints("client", ClientModInitializer.class, entrypoint -> {
            count[0]++;
            entrypoint.onInitializeClient();
        });
        return count[0];
    }

    @Override
    public String runtimeNamespace() {
        return runtimeNamespace;
    }

    @Override
    public java.net.URLClassLoader gameClassLoader() {
        return gameLoader;
    }

    @Override
    public Map<String, List<String>> mixinConfigsByMod() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (ModContainer mod : loader.getAllMods()) {
            if (!"fabric".equals(mod.getMetadata().getType())) continue;
            if (mod.getMetadata() instanceof LoaderModMetadata meta) {
                List<String> configs = List.copyOf(meta.getMixinConfigs(EnvType.CLIENT));
                if (!configs.isEmpty()) out.put(mod.getMetadata().getId(), configs);
            }
        }
        return out;
    }

    @Override
    public Path modPath(String modId) {
        return modPath(modId, new java.util.HashSet<>());
    }

    private Path modPath(String modId, java.util.Set<String> seen) {
        if (!seen.add(modId)) return null;
        ModContainer mod = loader.getModContainer(modId).orElse(null);
        if (mod == null) return null;
        try {
            return mod.getOrigin().getPaths().stream().findFirst().orElse(null);
        } catch (UnsupportedOperationException nested) {
            String parent = mod.getOrigin().getParentModId();
            String sub = mod.getOrigin().getParentSubLocation();
            if (parent == null || sub == null) return null;
            Path parentJar = modPath(parent, seen);
            if (parentJar == null) return null;
            String key = parentJar + "!" + sub;
            return nestedPaths.computeIfAbsent(key, k -> extractNested(parentJar, sub));
        }
    }

    private static Path extractNested(Path parentJar, String sub) {
        try (java.util.jar.JarFile jf = new java.util.jar.JarFile(parentJar.toFile())) {
            java.util.jar.JarEntry entry = jf.getJarEntry(sub);
            if (entry == null) throw new IllegalStateException("nested mod missing: " + sub + " in " + parentJar);
            Path out = Files.createTempFile("mcbridge-nested-", ".jar");
            try (var in = jf.getInputStream(entry)) {
                Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("cannot extract " + sub + " from " + parentJar, e);
        }
    }

    @Override
    public byte[] applyClassTweaks(String className, byte[] bytes) throws Exception {
        net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker tweaker = loader.getClassTweaker();
        // Fabric's AW transformer is only invoked for classes named in an
        // access-widener.  Applying it to every class (especially JDK classes)
        // makes the shaded classtweaker fail on unrelated bytecode.
        if (tweaker == null || !tweaker.getTargets().contains(className)) return bytes;
        org.objectweb.asm.ClassReader reader = new org.objectweb.asm.ClassReader(bytes);
        org.objectweb.asm.ClassWriter writer = new org.objectweb.asm.ClassWriter(reader, 0);
        org.objectweb.asm.ClassVisitor visitor = tweaker.createClassVisitor(
                org.objectweb.asm.Opcodes.ASM9, writer, (name, data) -> { });
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    @Override
    public void close() {
        // FabricLoaderImpl is a process-wide singleton; it cannot be reset safely
        // inside this JVM.  The child loader is closed by FabricAdapter.
        gameLoader = null;
        loader = null;
    }

    static final class AdapterLauncher implements net.fabricmc.loader.impl.launch.FabricLauncher {
        private final GameClassLoader target;
        private final Path gameDir;
        private final Path gameJar;
        private final List<Path> classpath;
        private final net.fabricmc.loader.impl.launch.MappingConfiguration mappings =
                new net.fabricmc.loader.impl.launch.MappingConfiguration();

        AdapterLauncher(GameClassLoader target, Path gameDir, Path gameJar, List<Path> classpath) {
            this.target = target;
            this.gameDir = gameDir;
            this.gameJar = gameJar;
            this.classpath = classpath == null ? List.of() : List.copyOf(classpath);
        }

        @Override
        public net.fabricmc.loader.impl.launch.MappingConfiguration getMappingConfiguration() {
            return mappings;
        }

        @Override
        public void addToClassPath(Path path, String... allowedPrefixes) {
            target.addPath(path);
        }

        @Override
        public void setAllowedPrefixes(Path path, String... prefixes) {
            // The neutral loader does not enforce package prefixes; Mixin/transformer
            // ownership is handled by the host pipeline.
        }

        @Override
        public void setValidParentClassPath(Collection<Path> paths) {
            // no-op: the system loader is the only parent.
        }

        @Override
        public net.fabricmc.api.EnvType getEnvironmentType() {
            return net.fabricmc.api.EnvType.CLIENT;
        }

        @Override
        public boolean isClassLoaded(String name) {
            try {
                Class.forName(name, false, target);
                return true;
            } catch (ClassNotFoundException e) {
                return false;
            }
        }

        @Override
        public Class<?> loadIntoTarget(String name) throws ClassNotFoundException {
            return Class.forName(name, true, target);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            return target.getResourceAsStream(name);
        }

        @Override
        public ClassLoader getTargetClassLoader() {
            return target;
        }

        @Override
        public byte[] getClassByteArray(String name, boolean runTransformers) throws IOException {
            String resource = name.replace('.', '/') + ".class";
            try (InputStream in = target.getResourceAsStream(resource)) {
                if (in != null) return in.readAllBytes();
            }
            try (InputStream in = ClassLoader.getSystemResourceAsStream(resource)) {
                if (in != null) return in.readAllBytes();
            }
            throw new IOException("class not found: " + name);
        }

        @Override
        public Manifest getManifest(Path originPath) {
            try (java.util.jar.JarFile jar = new java.util.jar.JarFile(originPath.toFile())) {
                return jar.getManifest();
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public boolean isDevelopment() {
            return false;
        }

        @Override
        public String getEntrypoint() {
            return "net.minecraft.client.main.Main";
        }

        @Override
        public List<Path> getClassPath() {
            return classpath;
        }
    }
}
