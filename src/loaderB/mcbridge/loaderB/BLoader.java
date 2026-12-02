package mcbridge.loaderB;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * 扮演 Fabric Loader 一侧的入口。
 *
 * 现实中 Fabric 先 MixinBootstrap.init() 建好全局 transformer，再开
 * KnotClassLoader 扫 fabric.mod.json。拆成两阶段是必需的。
 */
public final class BLoader {

    private BLoader() {
    }

    public static URLClassLoader attach(URL[] urls, ClassLoader parent) throws Exception {
        return mcbridge.shared.LoaderSupport.attach(
                "Fabric", urls, parent, "mcbridge.loaderB.PhantomB");
    }

    public static void init(URLClassLoader loader) throws Exception {
        mcbridge.shared.LoaderSupport.init(loader, "mcbridge.modb.FabricLikeMod");
    }
}
