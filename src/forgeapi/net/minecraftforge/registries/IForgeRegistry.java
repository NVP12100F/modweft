package net.minecraftforge.registries;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;

public class IForgeRegistry {
    private final Map<Object, Object> values = new HashMap<>();

    public void register(Identifier id, Object value) {
        values.put(id, value);
    }

    public Optional<Object> getHolder(Object value) {
        if (values.containsValue(value)) {
            return Optional.of(value);
        }
        return Optional.ofNullable(values.get(value));
    }
}
