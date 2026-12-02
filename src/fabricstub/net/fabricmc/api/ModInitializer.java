package net.fabricmc.api;

/**
 * 桩：真 Fabric 里这个接口由 Fabric Loader 调，这里由我们的加载器调。
 *
 * 一个空接口就够了 —— 模组只需要"实现它 + 写 onInitialize"这个约定，
 * 而约定本身不含任何行为。
 */
public interface ModInitializer {

    void onInitialize();
}
