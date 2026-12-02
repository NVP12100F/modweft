package net.minecraftforge.eventbus.api.bus;

import java.lang.invoke.MethodHandles;
import java.util.Collection;
import java.util.Collections;

public interface BusGroup {
    BusGroup INSTANCE = new BusGroup() {
    };
    BusGroup DEFAULT = INSTANCE;

    default Collection<?> register(MethodHandles.Lookup lookup, Object target) {
        return Collections.emptyList();
    }
}
