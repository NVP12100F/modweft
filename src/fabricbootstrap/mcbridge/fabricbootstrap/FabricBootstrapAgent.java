package mcbridge.fabricbootstrap;

import java.lang.instrument.Instrumentation;

/**
 * Fabric host 模式的最小 javaagent。
 *
 * <p>这个 jar 不能包含 ASM、Mixin、Fabric stub 或任何会和 Fabric Loader
 * 重复的 class：JVM 会把 -javaagent 的 jar 追加到 system classpath，
 * Fabric 的 LoaderUtil.verifyClasspath 会扫描它。这里只保留一个
 * 无依赖的 premain，用来证明 ModWeft 可以在 Fabric Loader 启动时存在，
 * 同时不污染 Fabric 的 classpath。真正的 guest transformer 在后续阶段
 * 由独立的 guest jar 挂入。</p>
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
    }
}
