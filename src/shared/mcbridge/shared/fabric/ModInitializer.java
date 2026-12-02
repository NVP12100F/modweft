package mcbridge.shared.fabric;

/**
 * 扮演 net.fabricmc.api.ModInitializer。
 *
 * Fabric 模组在 fabric.mod.json 里声明
 *   "entrypoints": { "main": ["com.example.MyMod"] }
 * 加载器会实例化这个类并调用 onInitialize()。
 *
 * 宿主（Forge/NeoForge）没有这个概念，所以桥接层要把它翻译成宿主的生命周期事件。
 */
public interface ModInitializer {

    void onInitialize();
}
