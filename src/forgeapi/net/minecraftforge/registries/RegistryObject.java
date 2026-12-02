package net.minecraftforge.registries;

public class RegistryObject<T> {
    private final String name;

    public RegistryObject() {
        this("mcbridge");
    }

    public RegistryObject(String name) {
        this.name = name;
    }

    public T get() {
        return null;
    }

    public String getName() {
        return name;
    }
}
