package net.neoforged.fml;

public class ModLoadingContext {
    public static final ModLoadingContext INSTANCE = new ModLoadingContext();

    public static ModLoadingContext get() {
        return INSTANCE;
    }

    public void registerExtensionPoint(Class<?> point, java.util.function.Supplier<?> extension) {
    }

    public ModContainer getActiveContainer() {
        return ModContainer.INSTANCE;
    }

    public ModContainer getActiveModContainer() {
        return ModContainer.INSTANCE;
    }
}
