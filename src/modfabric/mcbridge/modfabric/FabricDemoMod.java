package mcbridge.modfabric;

import mcbridge.shared.Game;
import mcbridge.shared.fabric.ModInitializer;

/**
 * 一个真实形态的 Fabric 模组：实现 ModInitializer，靠 fabric.mod.json 的
 * entrypoints.main 被加载器发现。
 *
 * 它依赖 fabric-api，所以桥接层应该明确报出"宿主没有等价实现"。
 */
public final class FabricDemoMod implements ModInitializer {

    @Override
    public void onInitialize() {
        Game.get().register("fabric_demo", "item:fabric_demo_item");
    }
}
