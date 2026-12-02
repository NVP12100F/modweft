package net.neoforged.fml.loading;

import net.neoforged.api.distmarker.Dist;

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
}
