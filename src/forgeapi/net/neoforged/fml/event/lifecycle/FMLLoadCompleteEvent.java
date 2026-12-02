package net.neoforged.fml.event.lifecycle;

import java.util.concurrent.CompletableFuture;

public class FMLLoadCompleteEvent {
    public FMLLoadCompleteEvent() {
    }

    public CompletableFuture<Void> enqueueWork(Runnable runnable) {
        runnable.run();
        return CompletableFuture.completedFuture(null);
    }
}
