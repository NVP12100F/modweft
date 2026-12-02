package net.minecraftforge.fml;

public class ModLoadingContext {
    private static final ModLoadingContext INSTANCE = new ModLoadingContext();

    protected ModLoadingContext() {
    }

    public static ModLoadingContext get() {
        return INSTANCE;
    }

    public ModContainer getActiveContainer() {
        return ModContainer.INSTANCE;
    }

    public ModContainer getContainer() {
        return ModContainer.INSTANCE;
    }
}
