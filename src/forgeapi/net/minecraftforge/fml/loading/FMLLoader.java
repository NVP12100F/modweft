package net.minecraftforge.fml.loading;

import java.nio.file.Path;
import net.minecraftforge.api.distmarker.Dist;

public final class FMLLoader {
    private FMLLoader() {
    }

    public static Path getGamePath() {
        return Path.of(System.getProperty("mcbridge.gameDir",
                System.getProperty("user.dir", ".")));
    }

    public static Dist getDist() {
        return Dist.CLIENT;
    }

    public static boolean isProduction() {
        return true;
    }
}
