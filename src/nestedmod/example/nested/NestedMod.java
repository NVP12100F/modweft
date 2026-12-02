package example.nested;

import example.lib.Greeter;

/**
 * 入口类本身只引用嵌套 jar 里的类。如果加载器没把 "jars" 解出来加进 classpath，
 * 这个类一解析就 NoClassDefFoundError，连 onInitialize 都跑不到。
 */
public final class NestedMod {

    private NestedMod() {}

    public static void onInitialize() {
        System.out.println("[nestedmod] entrypoint, lib says: " + Greeter.greet());
    }
}
