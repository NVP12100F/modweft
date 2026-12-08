package mcbridge.fabricbootstrap;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Fabric host 模式的最小 javaagent。
 *
 * <p>这个 jar 不能包含 ASM、Mixin、Fabric stub 或任何会和 Fabric Loader
 * 重复的 class：JVM 会把 -javaagent 的 jar 追加到 system classpath，
 * Fabric 的 LoaderUtil.verifyClasspath 会扫描它。这里只保留一个
 * 无依赖的 premain，然后用独立的 child classloader 挂入 guest jar。
 * guest jar 自己带 ASM，父加载器是 platform，不会污染 Fabric 的
 * system classpath。</p>
 */
public final class FabricBootstrapAgent {
    private FabricBootstrapAgent() {}

    public static void premain(String args, Instrumentation inst) {
        String command = System.getProperty("sun.java.command", "");
        String mainClass = command;
        int space = command.indexOf(' ');
        if (space >= 0) {
            mainClass = command.substring(0, space);
        }

        System.setProperty("mcbridge.fabric.bootstrap", "true");
        System.out.println("[fabric-bootstrap] premain, main=" + mainClass
                + ", args=" + args);

        installGuest(inst);
    }

    private static void installGuest(Instrumentation inst) {
        try {
            Path self = Paths.get(FabricBootstrapAgent.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            Path guest = self.resolveSibling("mcbridge-fabric-guest.jar");
            if (!Files.isRegularFile(guest)) {
                System.out.println("[fabric-bootstrap] guest jar not found: " + guest);
                return;
            }

            URL url = guest.toUri().toURL();
            URLClassLoader loader = new URLClassLoader(new URL[]{url},
                    ClassLoader.getPlatformClassLoader());
            Class<?> type = Class.forName("mcbridge.fabricguest.FabricGuestTransformer",
                    true, loader);
            ClassFileTransformer transformer =
                    (ClassFileTransformer) type.getDeclaredConstructor().newInstance();
            inst.addTransformer(transformer, false);
            System.out.println("[fabric-bootstrap] guest transformer installed: "
                    + guest.getFileName() + " (isolated classloader)");
        } catch (Throwable t) {
            System.out.println("[fabric-bootstrap] guest install failed: " + t);
            t.printStackTrace(System.out);
        }
    }
}
