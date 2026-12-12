package mcbridge.agent;

import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import mcbridge.meta.FabricAdapter;
import mcbridge.meta.MetaTransformer;
import mcbridge.meta.NeoForgeAdapter;
import mcbridge.meta.NeoForgeBridge;
import mcbridge.meta.TransformerPipeline;
import mcbridge.meta.UnifiedMixinService;

/**
 * Phase 1-4 meta host wiring.  Enabled only with -Dmcbridge.meta=true so the
 * normal single-loader path remains untouched.
 */
public final class MetaHost {
    private static FabricAdapter fabric;
    private static NeoForgeAdapter neo;
    private static MetaTransformer transformer;
    private static boolean installed;
    private static boolean preLaunchRan;
    private static boolean mainRan;
    private static boolean clientRan;

    private MetaHost() { }

    public static synchronized void start(Instrumentation inst, Path gameDir, Path modsDir, Path gameJar) {
        if (fabric != null) return;
        if (modsDir == null || !Files.isDirectory(modsDir)) {
            System.out.println("[meta] no mods directory, skipped");
            return;
        }
        try {
            List<Path> classpath = new ArrayList<>();
            for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
                if (!entry.isBlank()) classpath.add(Path.of(entry).toAbsolutePath());
            }

            fabric = FabricAdapter.create(gameDir);
            AtomicBoolean fabricReady = new AtomicBoolean();
            TransformerPipeline pipeline = new TransformerPipeline();
            pipeline.add("fabric-class-tweaker", 100, true,
                    (name, bytes) -> fabricReady.get() && !"net/minecraft/client/Minecraft".equals(name)
                            ? fabric.bridge().applyClassTweaks(name, bytes) : bytes);
            // Fabric's own Mixin bootstrap may register a transformer while
            // FabricLoaderImpl.load() runs.  Install ours before discovery so
            // the AW stage is first in the JVM transformer chain.
            transformer = new MetaTransformer(pipeline);
            inst.addTransformer(transformer, false);
            installed = true;
            // Fabric's public API must be visible to the neutral host (Mixin
            // plugins and Fabric mods call FabricLoader) and to the adapter
            // child.  Fabric Loader is already a single process-wide singleton,
            // so put the real jar on the system path instead of stubbing it.
            Path libRoot = gameDir.toAbsolutePath();
            while (libRoot != null && !Files.isDirectory(libRoot.resolve("libraries"))) {
                libRoot = libRoot.getParent();
            }
            if (libRoot != null) {
                Path fl = libRoot.resolve("libraries/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar");
                if (Files.isRegularFile(fl)) {
                    inst.appendToSystemClassLoaderSearch(new java.util.jar.JarFile(fl.toFile()));
                    System.out.println("[meta] system path += fabric-loader");
                }
            }
            fabric.discover(gameDir, modsDir, gameJar, classpath);
            fabricReady.set(true);
            UnifiedMixinService.install(ModLoader::registerMixinConfig);
            int fabricMixins = UnifiedMixinService.registerFabric(fabric.bridge());
            System.out.println("[meta] fabric adapter: mods=" + fabric.bridge().modCount()
                    + " entrypoints=" + fabric.bridge().entrypointCount("main")
                    + " mixin_configs_registered=" + fabricMixins
                    + " namespace=" + fabric.bridge().runtimeNamespace());

            try {
                neo = NeoForgeAdapter.create(gameDir);
                neo.discover(modsDir);
                NeoForgeBridge bridge = neo.bridge();
                int neoMixins = UnifiedMixinService.registerNeoForge(bridge);
                System.out.println("[meta] neoforge adapter: mods=" + bridge.modCount()
                        + " modlist=" + bridge.modListSize()
                        + " mixin_configs=" + bridge.mixinConfigCount()
                        + " mixin_configs_registered=" + neoMixins
                        + " at_files=" + bridge.accessTransformerRules()
                        + " errors=" + bridge.errors().size());
                pipeline.add("neoforge-access-transformer", 200, true,
                        (name, bytes) -> bridge.applyAccessTransformers(name, bytes));
            } catch (Throwable t) {
                System.out.println("[meta] neoforge adapter skipped: " + t);
            }

            // Mixin plugins (Sodium's PlatformMixinOverrides, Iris plugins)
            // resolve META-INF/services through the thread context loader.
            // The host has no Knot, so publish the Fabric game loader here.
            Thread.currentThread().setContextClassLoader(fabric.bridge().gameClassLoader());
            System.out.println("[meta] pipeline=" + String.join(" -> ", pipeline.names()));
        } catch (Throwable t) {
            System.out.println("[meta] startup failed, falling back to single-loader: " + t);
            t.printStackTrace(System.out);
        }
    }

    public static synchronized void startPreLaunch() {
        if (fabric == null || preLaunchRan) return;
        preLaunchRan = true;
        try {
            int count = fabric.invokePreLaunchEntrypoints();
            System.out.println("[meta][fabric] preLaunch entrypoints=" + count);
        } catch (Throwable t) {
            System.out.println("[meta][fabric] preLaunch entrypoints failed: " + t);
            t.printStackTrace(System.out);
            throw new IllegalStateException("Fabric preLaunch entrypoints failed", t);
        }
    }

    public static synchronized void startMain() {
        if (fabric == null || mainRan) return;
        mainRan = true;
        try {
            int count = fabric.invokeMainEntrypoints();
            System.out.println("[meta][fabric] main entrypoints=" + count);
        } catch (Throwable t) {
            System.out.println("[meta][fabric] main entrypoints failed: " + t);
            t.printStackTrace(System.out);
            throw new IllegalStateException("Fabric main entrypoints failed", t);
        }
    }

    /** Called from the injected setFullscreen callback in Minecraft.<init>. */
    public static void onClientConstructed(Object minecraft) {
        if (fabric == null) return;
        synchronized (MetaHost.class) {
            if (clientRan) return;
            clientRan = true;
            try {
                int count = fabric.invokeClientEntrypoints(minecraft);
                System.out.println("[meta][fabric] client entrypoints=" + count
                        + " gameInstance=" + minecraft.getClass().getName());
            } catch (Throwable t) {
                System.out.println("[meta][fabric] client entrypoints failed: " + t);
                t.printStackTrace(System.out);
                throw new IllegalStateException("Fabric client entrypoints failed", t);
            }
        }
    }

    public static synchronized void install(Instrumentation inst) {
        if (transformer == null || installed) return;
        inst.addTransformer(transformer, false);
        installed = true;
        System.out.println("[meta] transformer installed last (runs first)");
    }

    public static synchronized String status() {
        if (fabric == null) return "off";
        return "fabric=" + fabric.bridge().modCount()
                + ", neo=" + (neo == null ? 0 : neo.bridge().modCount())
                + ", preLaunch=" + preLaunchRan
                + ", main=" + mainRan
                + ", client=" + clientRan
                + ", changed=" + (transformer == null ? 0 : transformer.changedCount())
                + ", failed=" + (transformer == null ? 0 : transformer.failedCount());
    }
}
