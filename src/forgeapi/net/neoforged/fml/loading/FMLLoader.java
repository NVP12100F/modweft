package net.neoforged.fml.loading;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;

public final class FMLLoader {
    private static final FMLLoader INSTANCE = new FMLLoader();

    private FMLLoader() {
    }

    public static FMLLoader getCurrent() {
        return INSTANCE;
    }

    public Dist getDist() {
        return Dist.CLIENT;
    }

    public static boolean isProduction() {
        return false;
    }

    /** 真实 FML 在模块层启动后返回装载清单；ModWeft 直接返回已登记的 ModList。 */
    public ModList getLoadingModList() {
        return ModList.get();
    }

    public ModList getCurrentLoadingModList() {
        return ModList.get();
    }
}