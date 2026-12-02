package mcbridge.shared.host;

import java.util.List;

import mcbridge.shared.bridge.ModDescriptor;
import mcbridge.shared.fabric.ModInitializer;

/**
 * 宿主侧的模组容器。
 *
 * 在真实 NeoForge 里对应 ModContainer + FMLModContainer；
 * 在这里它只做一件事：把一个 ModDescriptor 的 entrypoint 类实例化，
 * 并当成 ModInitializer 调起来。
 *
 * 注意它不关心这个模组原本是 fabric 还是 forge——归一化在这一层已经完成了。
 */
public final class HostModContainer {

    private final ModDescriptor descriptor;
    private final ClassLoader loader;

    public HostModContainer(ModDescriptor descriptor, ClassLoader loader) {
        this.descriptor = descriptor;
        this.loader = loader;
    }

    public String id() {
        return descriptor.modId;
    }

    public ModDescriptor descriptor() {
        return descriptor;
    }

    /** 触发某个 entrypoint。point 对应 fabric.mod.json 里的 key，例如 main / client。 */
    public void invokeEntrypoint(String point) throws Exception {
        List<String> classNames = descriptor.entrypoints.get(point);
        if (classNames == null || classNames.isEmpty()) {
            return;
        }
        for (String className : classNames) {
            Class<?> type = Class.forName(className, true, loader);
            Object instance = type.getDeclaredConstructor().newInstance();
            if (!(instance instanceof ModInitializer)) {
                throw new IllegalStateException(
                        className + " 声明在 entrypoint " + point + " 里，但没有实现 ModInitializer");
            }
            ((ModInitializer) instance).onInitialize();
        }
    }
}
