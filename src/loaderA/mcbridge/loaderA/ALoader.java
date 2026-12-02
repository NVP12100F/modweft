package mcbridge.loaderA;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * 扮演 Forge（ModLauncher）一侧的入口。
 *
 * 现实中 Forge 走 BootstrapLauncher -> 建 ModuleLayer -> ModLauncher.run，
 * 再扫 mods.toml。这里把"注册 mixin"与"初始化模组"拆成两步，
 * 因为合并成一步会导致先跑的加载器独占已加载的游戏字节码。
 */
public final class ALoader {

    private ALoader() {
    }

    /** 阶段一：只挂转换器，不碰游戏类。 */
    public static URLClassLoader attach(URL[] urls, ClassLoader parent) throws Exception {
        return mcbridge.shared.LoaderSupport.attach(
                "Forge", urls, parent, "mcbridge.loaderA.PhantomA");
    }

    /** 阶段二：初始化自己的模组。 */
    public static void init(URLClassLoader loader) throws Exception {
        mcbridge.shared.LoaderSupport.init(loader, "mcbridge.moda.ForgeLikeMod");
    }
}
