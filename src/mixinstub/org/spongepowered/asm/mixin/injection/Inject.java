package org.spongepowered.asm.mixin.injection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 编译期桩，见 {@link org.spongepowered.asm.mixin.Mixin}。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Inject {
    String[] method() default {};

    At[] at() default {};

    boolean cancellable() default false;

    int require() default -1;

    int expect() default 1;
}
