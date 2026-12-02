package mcbridge.modb;

import mcbridge.shared.Game;

/** 一个"Fabric 风格"的模组，只能被 BLoader 的命名空间加载。 */
public final class FabricLikeMod {

    private FabricLikeMod() {
    }

    public static void init() {
        Game.get().register("FabricMod", "item:fabric_example");
    }
}
