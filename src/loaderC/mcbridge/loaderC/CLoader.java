package mcbridge.loaderC;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * 扮演 NeoForge 一侧的入口。
 *
 * 它和 Forge 在真实世界里结构几乎相同（都是 ModLauncher + SecureJarHandler），
 * 差别在包名（net.neoforged）和 fml 生命周期实现。这个"几乎相同"正是
 * Forge 与 NeoForge 无法共存的根源：两套结构对称的系统都想当唯一的宿主。
 */
public final class CLoader {

    private CLoader() {
    }

    public static URLClassLoader attach(URL[] urls, ClassLoader parent) throws Exception {
        return mcbridge.shared.LoaderSupport.attach(
                "NeoForge", urls, parent, "mcbridge.loaderC.PhantomC");
    }

    public static void init(URLClassLoader loader) throws Exception {
        mcbridge.shared.LoaderSupport.init(loader, "mcbridge.modc.NeoLikeMod");
    }
}
