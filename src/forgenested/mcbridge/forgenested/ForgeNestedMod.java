package mcbridge.forgenested;

import example.lib.Greeter;

/**
 * Forge 风格清单 + jar-in-jar：入口类只引用 META-INF/jarjar/nested-lib.jar 里的类。
 * 加载器不读 metadata.json 的话，这个类一解析就 NoClassDefFoundError。
 */
public final class ForgeNestedMod {

    private ForgeNestedMod() {}

    public static void onInitialize() {
        System.out.println("[forgenested] entrypoint, lib says: " + Greeter.greet());
    }
}
