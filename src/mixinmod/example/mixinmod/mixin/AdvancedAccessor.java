package example.mixinmod.mixin;

import example.mixinmod.AdvancedTarget;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(AdvancedTarget.class)
public interface AdvancedAccessor {
    @Accessor("secret")
    int getSecret();

    @Accessor("secret")
    void setSecret(int value);

    @Invoker("hidden")
    int callHidden(int x);
}
