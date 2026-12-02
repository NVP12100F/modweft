package mcbridge.moda;

import mcbridge.shared.Game;

/** 一个"Forge 风格"的模组，只能被 ALoader 的命名空间加载。 */
public final class ForgeLikeMod {

    private ForgeLikeMod() {
    }

    public static void init() {
        Game.get().register("ForgeMod", "block:forge_example");
    }
}
