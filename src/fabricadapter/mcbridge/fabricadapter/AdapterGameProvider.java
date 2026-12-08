package mcbridge.fabricadapter;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import net.fabricmc.loader.impl.game.GameProvider;
import net.fabricmc.loader.impl.game.patch.GameTransformer;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.metadata.BuiltinModMetadata;
import net.fabricmc.loader.impl.util.Arguments;

/**
 * Minimal GameProvider for a Minecraft client launched by the neutral host.
 * The host has already built the vanilla classpath, so there is no game jar
 * discovery or game patch here.
 */
final class AdapterGameProvider implements GameProvider {
    private final Path gameDir;
    private final Path gameJar;

    AdapterGameProvider(Path gameDir, Path gameJar) {
        this.gameDir = gameDir;
        this.gameJar = gameJar;
    }

    @Override
    public String getGameId() {
        return "minecraft";
    }

    @Override
    public String getGameName() {
        return "Minecraft";
    }

    @Override
    public String getRawGameVersion() {
        return "26.3";
    }

    @Override
    public String getNormalizedGameVersion() {
        return "26.3";
    }

    @Override
    public Collection<BuiltinMod> getBuiltinMods() {
        try {
            Class<?> version = Class.forName("net.fabricmc.loader.api.Version", false,
                    AdapterGameProvider.class.getClassLoader());
            System.out.println("[meta][debug] Version=" + version
                    + " loader=" + version.getClassLoader()
                    + " code=" + version.getProtectionDomain().getCodeSource());
            System.out.println("[meta][debug] BuiltinModMetadata loader="
                    + BuiltinModMetadata.class.getClassLoader());
        } catch (Throwable t) {
            System.out.println("[meta][debug] version inspect failed: " + t);
        }
        return List.of(
                new BuiltinMod(List.of(gameJar),
                        new BuiltinModMetadata.Builder("minecraft", "26.3")
                                .setName("Minecraft").build())
        );
    }

    @Override
    public String getEntrypoint() {
        return "net.minecraft.client.main.Main";
    }

    @Override
    public Path getLaunchDirectory() {
        return gameDir;
    }

    @Override
    public boolean requiresUrlClassLoader() {
        return false;
    }

    @Override
    public Set<BuiltinTransform> getBuiltinTransforms(String className) {
        return Set.of();
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean locateGame(FabricLauncher launcher, String[] args) {
        return true;
    }

    @Override
    public void initialize(FabricLauncher launcher) {
    }

    @Override
    public GameTransformer getEntrypointTransformer() {
        return null;
    }

    @Override
    public void unlockClassPath(FabricLauncher launcher) {
    }

    @Override
    public void launch(ClassLoader loader) {
    }

    @Override
    public Arguments getArguments() {
        return new Arguments();
    }

    @Override
    public String[] getLaunchArguments(boolean sanitize) {
        return new String[0];
    }

    @Override
    public String getRuntimeNamespace(String defaultNs) {
        return "official";
    }

    @Override
    public String getDefaultModDistributionNamespace(String defaultNs) {
        return "official";
    }
}
