package net.minecraftforge.fml.loading;

import net.minecraftforge.api.distmarker.Dist;

public final class FMLEnvironment {
    public static final Dist dist = Dist.CLIENT;
    public static final boolean production = true;

    private FMLEnvironment() {
    }
}
