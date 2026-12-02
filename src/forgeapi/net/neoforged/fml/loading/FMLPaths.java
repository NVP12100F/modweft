package net.neoforged.fml.loading;

import java.nio.file.Path;

public final class FMLPaths {
    public static final FMLPaths GAMEDIR = new FMLPaths("");
    public static final FMLPaths CONFIGDIR = new FMLPaths("config");
    public static final FMLPaths LOGDIR = new FMLPaths("logs");

    private final String subdir;

    private FMLPaths(String subdir) {
        this.subdir = subdir;
    }

    public Path get() {
        Path base = Path.of(System.getProperty("mcbridge.gameDir",
                System.getProperty("user.dir")));
        return subdir.isEmpty() ? base : base.resolve(subdir);
    }
}
