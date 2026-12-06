package mcbridge.agent;

/** 给桩类用的出口：桩在 bootstrap，只能靠反射摸到这里。 */
public final class Bridge {

    private Bridge() {}

    public static boolean isModLoaded(String modId) {
        return modId != null && ModLoader.isLoaded(modId);
    }

    public static int modCount() {
        return ModLoader.count();
    }

    /** 模组版本；给 FabricLoader.getModContainer 用。 */
    public static String modVersion(String modId) {
        return ModLoader.versionOf(modId);
    }

    /** 给 ModMenu 的 FabricLoader.getAllMods() 用：{loader,id,version,jar}。 */
    public static java.util.List<String[]> mods() {
        return ModLoader.modSnapshot();
    }

    /** 游戏目录；modsDir 的父目录就是游戏目录。 */
    public static java.nio.file.Path gameDir() {
        java.nio.file.Path mods = ModLoader.modsDir();
        return mods == null ? java.nio.file.Path.of(".") : mods.toAbsolutePath().getParent();
    }

    /** 游戏目录下的 config 目录；modsDir 的父目录就是游戏目录。 */
    public static java.nio.file.Path configDir() {
        return gameDir().resolve("config");
    }
}
