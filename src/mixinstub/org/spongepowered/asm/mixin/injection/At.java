package org.spongepowered.asm.mixin.injection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 编译期桩：注入点，只用到 value（HEAD / TAIL）。 */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface At {
    String value() default "";

    String target() default "";

    int ordinal() default -1;
}
