package mcbridge.modfabric2;

import mcbridge.shared.Game;
import mcbridge.shared.fabric.ModInitializer;

/**
 * 第二个 Fabric 模组：不依赖 fabric-api，用来对照顶级依赖体检的差异。
 *
 * 这类模组正是桥接最容易跑通的部分——它只用 Minecraft 自身和加载器接口，
 * 没有额外的 API 契约需要翻译。
 */
public final class FabricCleanMod implements ModInitializer {

    @Override
    public void onInitialize() {
        Game.get().register("fabric_clean", "block:fabric_clean_block");
    }
}
