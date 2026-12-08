package mcbridge.meta;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * System-side entry for the embedded FML 12.0.17 metadata adapter.  FML and its
 * parser dependencies live in a child loader; the host only sees a small
 * bridge interface.
 */
public final class NeoForgeAdapter implements AutoCloseable {
    private final List<Path> classpath;
    private URLClassLoader loader;
    private NeoForgeBridge bridge;

    public NeoForgeAdapter(List<Path> classpath) {
        this.classpath = List.copyOf(classpath);
    }

    public static NeoForgeAdapter create(Path gameDir) {
        Path root = gameDir.toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("libraries"))) {
            root = root.getParent();
        }
        if (root == null) throw new IllegalStateException("cannot find .minecraft above " + gameDir);

        Path project = Path.of(System.getProperty("mcbridge.project.dir", ".")).toAbsolutePath();
        Path neoLib = project.resolve("lib/neoforge");
        List<Path> cp = new ArrayList<>();
        addIfExists(cp, neoLib.resolve("loader-12.0.17.jar"));
        addIfExists(cp, neoLib.resolve("core-3.9.0.jar"));
        addIfExists(cp, neoLib.resolve("toml-3.9.0.jar"));
        addIfExists(cp, neoLib.resolve("maven-artifact-3.10.0.jar"));
        addIfExists(cp, neoLib.resolve("plexus-utils-3.5.1.jar"));
        addIfExists(cp, neoLib.resolve("accesstransformers-11.0.2.jar"));
        addIfExists(cp, neoLib.resolve("at-parser-11.0.2.jar"));
        addIfExists(cp, neoLib.resolve("srgutils-1.0.10.jar"));

        Path libs = root.resolve("libraries");
        for (String asm : List.of("asm", "asm-tree", "asm-commons", "asm-util", "asm-analysis")) {
            addIfExists(cp, libs.resolve("org/ow2/asm/" + asm + "/9.10.1/" + asm + "-9.10.1.jar"));
        }
        addIfExists(cp, libs.resolve("com/mojang/logging/1.2.7/logging-1.2.7.jar"));
        addIfExists(cp, libs.resolve("org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar"));
        addIfExists(cp, libs.resolve("org/apache/logging/log4j/log4j-api/2.26.0/log4j-api-2.26.0.jar"));
        addIfExists(cp, libs.resolve("com/google/guava/guava/33.6.0-jre/guava-33.6.0-jre.jar"));
        addIfExists(cp, libs.resolve("org/jspecify/jspecify/1.0.0/jspecify-1.0.0.jar"));
        addIfExists(cp, libs.resolve("org/apache/commons/commons-lang3/3.20.0/commons-lang3-3.20.0.jar"));
        addIfExists(cp, Path.of(System.getProperty("mcbridge.neoforge.adapter.jar",
                "out/jars/mcbridge-neoforge-adapter.jar")).toAbsolutePath());
        return new NeoForgeAdapter(cp);
    }

    private static void addIfExists(List<Path> cp, Path path) {
        if (Files.isRegularFile(path)) cp.add(path);
    }

    public void discover(Path modsDir) throws Exception {
        if (classpath.isEmpty()) throw new IllegalStateException("NeoForge adapter classpath is empty");
        List<URL> urls = new ArrayList<>();
        for (Path path : classpath) urls.add(path.toUri().toURL());
        loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader());
        Class<?> impl = Class.forName("mcbridge.neoforgeadapter.NeoForgeAdapterImpl", true, loader);
        bridge = (NeoForgeBridge) impl.getDeclaredConstructor().newInstance();
        bridge.discover(modsDir);
    }

    public NeoForgeBridge bridge() {
        if (bridge == null) throw new IllegalStateException("not discovered");
        return bridge;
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
