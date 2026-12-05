package org.spongepowered.asm.mixin.injection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 编译期桩，见 {@link org.spongepowered.asm.mixin.Mixin}。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ModifyConstant {
    String[] method() default {};

    Constant[] constant() default {};

    boolean remap() default true;

    int require() default -1;

    int expect() default 1;
}
