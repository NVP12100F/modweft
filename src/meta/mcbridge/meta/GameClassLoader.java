package mcbridge.meta;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

/**
 * Neutral host game class loader.  Game classes still come from the JVM system
 * loader (the vanilla launcher classpath); adapter-added mod jars live here so
 * Fabric and NeoForge code can share one target instead of creating Knot or
 * ModuleClassLoader as the game loader.
 */
public final class GameClassLoader extends URLClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    public GameClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    public void addPath(Path path) {
        if (path == null) return;
        try {
            addURL(path.toUri().toURL());
        } catch (IOException e) {
            throw new IllegalStateException("cannot add " + path, e);
        }
    }

    @Override
    public String toString() {
        return "ModWeftGameClassLoader[" + getURLs().length + " urls]";
    }
}
