package mcbridge.modc;

import mcbridge.shared.Game;

/** 一个"NeoForge 风格"的模组，只能被 CLoader 的命名空间加载。 */
public final class NeoLikeMod {

    private NeoLikeMod() {
    }

    public static void init() {
        Game.get().register("NeoMod", "entity:neo_example");
    }
}
