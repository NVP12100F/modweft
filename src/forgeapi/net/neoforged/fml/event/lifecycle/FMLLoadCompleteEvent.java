package net.neoforged.fml.event.lifecycle;

import java.util.concurrent.CompletableFuture;
import net.neoforged.bus.api.Event;

public class FMLLoadCompleteEvent extends Event {
    public FMLLoadCompleteEvent() {
    }

    public CompletableFuture<Void> enqueueWork(Runnable runnable) {
        runnable.run();
        return CompletableFuture.completedFuture(null);
    }
}
