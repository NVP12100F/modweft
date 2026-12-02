package mcbridge.shared;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 扮演"唯一有权定义 Minecraft 类"的那一层。
 *
 * 它只对两类类走特殊路径：{@code Game}（固定）和调用方显式路由过来的类。
 * 特殊路径 = 读原始字节 -> 过全局转换链 -> defineClass。
 * 其余类交给 parent 正常加载，避免同一个类被定义两遍。
 *
 * 为什么要允许"额外路由"：映射桥接要翻译的并不是 Game，而是模组自己的类
 * （intermediary 名字全在模组的字节码里）。默认让所有类都过链是危险的——
 * 会把 shared 层自己、把 JDK 的类都拖进来。所以做成显式登记：
 * **谁需要翻译，谁登记**，没登记的类不碰。
 *
 * parent 一定要设成"加载了本类的那一层"，否则本类里引用的 TransformerChain
 * 会被解析到另一个命名空间，出现两份单例——这是双亲委托最容易踩的坑。
 */
public final class GameClassLoader extends URLClassLoader {

    private static final String TARGET = "mcbridge.shared.Game";

    private final List<String> routed = new CopyOnWriteArrayList<>();

    public GameClassLoader(URL[] urls, ClassLoader parent, Path sharedClassDir) throws IOException {
        super(urls, parent);
        // sharedClassDir 只用来确认目录存在；实际字节统一从 URL 读，便于路由任意类
        java.util.Objects.requireNonNull(sharedClassDir, "sharedClassDir");
    }

    /** 让某个类在定义前过一遍全局转换链（映射桥接就是靠这个接上来的）。 */
    public void routeThroughChain(String className) {
        routed.add(className);
    }

    public List<String> routedClasses() {
        return List.copyOf(routed);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!TARGET.equals(name) && !routed.contains(name)) {
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> existing = findLoadedClass(name);
            if (existing == null) {
                byte[] raw = readRaw(name);
                byte[] transformed = TransformerChain.get().apply(name, raw);
                existing = defineClass(name, transformed, 0, transformed.length);
            }
            if (resolve) {
                resolveClass(existing);
            }
            return existing;
        }
    }

    private byte[] readRaw(String className) throws ClassNotFoundException {
        String resource = className.replace('.', '/') + ".class";
        try (InputStream in = getResourceAsStream(resource)) {
            if (in == null) {
                throw new ClassNotFoundException(className + "（URL 里没有 " + resource + "）");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new ClassNotFoundException(className, e);
        }
    }
}
