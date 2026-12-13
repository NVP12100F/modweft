package net.neoforged.fml.event.lifecycle;

import java.util.concurrent.CompletableFuture;
import net.neoforged.bus.api.Event;

/** NeoForge 通用初始化阶段事件。 */
public class FMLCommonSetupEvent extends Event {
    public FMLCommonSetupEvent() {
    }

    public CompletableFuture<Void> enqueueWork(Runnable runnable) {
        runnable.run();
        return CompletableFuture.completedFuture(null);
    }
}
