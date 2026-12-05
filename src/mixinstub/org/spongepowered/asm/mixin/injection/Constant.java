package org.spongepowered.asm.mixin.injection;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 编译期桩，见 {@link org.spongepowered.asm.mixin.Mixin}。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Constant {
    boolean nullValue() default false;

    int intValue() default 0;

    float floatValue() default 0.0F;

    long longValue() default 0L;

    double doubleValue() default 0.0D;

    String stringValue() default "";

    Class<?> classValue() default Object.class;

    int ordinal() default -1;

    String slice() default "";

    boolean log() default false;
}
