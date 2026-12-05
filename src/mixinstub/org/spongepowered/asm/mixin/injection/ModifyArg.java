package org.spongepowered.asm.mixin.injection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 编译期桩：@ModifyArg(method=..., at=@At(value="INVOKE", target="..."), index=0)。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyArg {
    String[] method();

    At[] at();

    int index() default 0;

    boolean remap() default true;

    int require() default -1;
}
