package mcbridge.meta;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * System-side entry to the embedded Fabric Loader.  Fabric Loader and the
 * adapter implementation live in a child loader whose parent is the platform
 * loader, so Fabric's shaded ASM never becomes a second system-wide ASM.
 */
public final class FabricAdapter implements AutoCloseable {
    private final Path fabricLoaderJar;
    private final Path adapterJar;
    private final List<Path> supportJars;
    private URLClassLoader loader;
    private FabricBridge bridge;

    public FabricAdapter(Path fabricLoaderJar, Path adapterJar, List<Path> supportJars) {
        this.fabricLoaderJar = fabricLoaderJar;
        this.adapterJar = adapterJar;
        this.supportJars = supportJars == null ? List.of() : List.copyOf(supportJars);
    }

    public static FabricAdapter create(Path gameDir) {
        Path root = gameDir.toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("libraries"))) {
            root = root.getParent();
        }
        if (root == null) {
            throw new IllegalStateException("cannot find .minecraft libraries above " + gameDir);
        }
        Path fabricLoader = root.resolve("libraries/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar");
        List<Path> support = new ArrayList<>();
        Path asmDir = root.resolve("libraries/org/ow2/asm");
        if (Files.isDirectory(asmDir)) {
            try (var stream = Files.walk(asmDir, 3)) {
                stream.filter(p -> p.getFileName().toString().matches("asm(-.*)?-9\\..*\\.jar"))
                        .sorted()
                        .forEach(support::add);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("cannot scan ASM jars", e);
            }
        }
        Path adapter = Path.of(System.getProperty("mcbridge.fabric.adapter.jar",
                "out/jars/mcbridge-fabric-adapter.jar")).toAbsolutePath();
        return new FabricAdapter(fabricLoader, adapter, support);
    }

    public void discover(Path gameDir, Path modsDir, Path gameJar, List<Path> classpath) throws Exception {
        if (!Files.isRegularFile(fabricLoaderJar)) {
            throw new IllegalStateException("Fabric Loader jar not found: " + fabricLoaderJar);
        }
        if (!Files.isRegularFile(adapterJar)) {
            throw new IllegalStateException("Fabric adapter jar not found: " + adapterJar);
        }
        List<URL> urls = new ArrayList<>();
        urls.add(fabricLoaderJar.toUri().toURL());
        urls.add(adapterJar.toUri().toURL());
        for (Path support : supportJars) {
            urls.add(support.toUri().toURL());
        }
        loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader());
        Class<?> impl = Class.forName("mcbridge.fabricadapter.FabricAdapterImpl", true, loader);
        bridge = (FabricBridge) impl.getDeclaredConstructor().newInstance();
        bridge.discover(gameDir, modsDir, gameJar, classpath);
    }

    public FabricBridge bridge() {
        if (bridge == null) throw new IllegalStateException("not discovered");
        return bridge;
    }

    public int invokePreLaunchEntrypoints() throws Exception {
        return bridge().invokePreLaunchEntrypoints();
    }

    public int invokeMainEntrypoints() throws Exception {
        return bridge().invokeMainEntrypoints();
    }

    public int invokeClientEntrypoints(Object gameInstance) throws Exception {
        return bridge().invokeClientEntrypoints(gameInstance);
    }

    public boolean isDiscovered() {
        return bridge != null;
    }

    @Override
    public void close() throws Exception {
        if (bridge != null) {
            try {
                bridge.close();
            } finally {
                bridge = null;
            }
        }
        if (loader != null) {
            loader.close();
            loader = null;
        }
    }
}
