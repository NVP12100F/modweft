package net.neoforged.fml.loading;

import net.neoforged.api.distmarker.Dist;

public final class FMLEnvironment {
    public static final Dist dist = Dist.CLIENT;

    private FMLEnvironment() {
    }

    public static Dist getDist() {
        return dist;
    }
}
