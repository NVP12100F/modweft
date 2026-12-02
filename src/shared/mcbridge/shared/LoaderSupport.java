package mcbridge.shared;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * 加载器实例的两阶段启动模板。
 *
 * 一开始我把"挂转换器"和"初始化模组"写在一起，结果实验暴露出真实问题：
 * 第一个加载器初始化模组时会触发 Game 类加载，此时后两家的转换器还没挂上，
 * 于是那份字节码只被第一家的转换器看到过。这不是实验环境的假象——
 * 真实世界里 Fabric 的 MixinBootstrap 和 Forge 的 ModLauncher 谁先跑，
 * 谁就能独占已经加载的游戏类。
 *
 * 所以正确顺序必须是两阶段：
 *   阶段一 attach：所有加载器各自挂好转换器，此时不能碰任何游戏类
 *   阶段二 init  ：才开始加载并初始化模组
 */
public final class LoaderSupport {

    private LoaderSupport() {
    }

    /**
     * 阶段一：开命名空间，把本加载器的转换器挂到共享链上。
     * 这个阶段只加载转换器本身，绝不触碰游戏类。
     */
    public static URLClassLoader attach(
            String owner,
            URL[] urls,
            ClassLoader parent,
            String transformerClass) throws Exception {

        URLClassLoader loader = new URLClassLoader(urls, parent);
        Class<?> transformerType = loader.loadClass(transformerClass);
        ClassTransformer transformer =
                (ClassTransformer) transformerType.getDeclaredConstructor().newInstance();
        TransformerChain.get().add(owner, transformer);
        return loader;
    }

    /**
     * 阶段二：加载并初始化本加载器自己的模组。
     * 只有在这一步之后，游戏类才会被真正定义并过一遍完整转换链。
     */
    public static void init(URLClassLoader loader, String modClass) throws Exception {
        loader.loadClass(modClass).getMethod("init").invoke(null);
    }
}
