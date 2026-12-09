package mcbridge.phase4probe.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Same mixin body for all three runtimes: official Fabric, official NeoForge,
 * and the ModWeft meta-loader.  At tick 20 and 100 it prints a small registry
 * snapshot, which is enough to compare "did the event fire" and "did the
 * registry reach the same size".
 */
@Mixin(Minecraft.class)
public class MinecraftTickProbe {
    private static int phase4probe$ticks;

    @Inject(method = "tick", at = @At("HEAD"))
    private void phase4probe$onTick(CallbackInfo ci) {
        phase4probe$ticks++;
        if (phase4probe$ticks == 20 || phase4probe$ticks == 100) {
            System.out.println("PHASE4_PROBE tick=" + phase4probe$ticks
                    + " items=" + BuiltInRegistries.ITEM.size()
                    + " blocks=" + BuiltInRegistries.BLOCK.size()
                    + " entityTypes=" + BuiltInRegistries.ENTITY_TYPE.size());
        }
    }
}
