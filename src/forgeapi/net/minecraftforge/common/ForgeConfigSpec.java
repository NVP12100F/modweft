package net.minecraftforge.common;

import net.minecraftforge.fml.config.IConfigSpec;

import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Forge 配置 API 的最小运行期桩。
 *
 * <p>只保留社区 Mod 在构造阶段真正会调用的 Builder / Value 形状：
 * 值不做 TOML 持久化，get() 始终返回 define 时给的默认值。这样配置界面类
 * Mod 可以先完成 @Mod 构造和字段初始化，不因为缺类直接 NoClassDefFoundError。
 */
public class ForgeConfigSpec implements IConfigSpec {

    /** TACZ 在客户端 tick 里会查配置是否已加载；桩配置始终可用。 */
    public boolean isLoaded() {
        return true;
    }

    public static final class Builder {
        public Builder push(String path) {
            return this;
        }

        public Builder pop() {
            return this;
        }

        public Builder comment(String comment) {
            return this;
        }

        /** TACZ 用变参形式写多行注释，字节码描述符是 ([Ljava/lang/String;)。 */
        public Builder comment(String... comment) {
            return this;
        }

        public Builder translation(String key) {
            return this;
        }

        public Builder worldRestart() {
            return this;
        }

        public <T> ConfigValue<T> define(String path, T defaultValue) {
            return new ConfigValue<>(defaultValue);
        }

        public BooleanValue define(String path, boolean defaultValue) {
            return new BooleanValue(defaultValue);
        }

        public IntValue defineInRange(String path, int defaultValue, int min, int max) {
            return new IntValue(defaultValue);
        }

        public FloatValue defineInRange(String path, float defaultValue, float min, float max) {
            return new FloatValue(defaultValue);
        }

        public DoubleValue defineInRange(String path, double defaultValue, double min, double max) {
            return new DoubleValue(defaultValue);
        }

        public <T> ConfigValue<T> defineInList(String path, T defaultValue,
                                               Collection<? extends T> acceptableValues) {
            return new ConfigValue<>(defaultValue);
        }

        public EnumValue defineEnum(String path, Enum<?> defaultValue) {
            return new EnumValue(defaultValue);
        }

        public ConfigValue<List<?>> defineListAllowEmpty(String path, List<?> defaultValue,
                                                         Supplier<?> newElement,
                                                         Predicate<?> validator) {
            return defineListAllowEmpty(defaultValue, newElement, validator);
        }

        @SuppressWarnings("unchecked")
        public ConfigValue<List<?>> defineListAllowEmpty(List<?> defaultValue,
                                                         Supplier<?> newElement,
                                                         Predicate<?> validator) {
            return (ConfigValue<List<?>>) (ConfigValue<?>) new ConfigValue<>(defaultValue);
        }

        public ForgeConfigSpec build() {
            return new ForgeConfigSpec();
        }
    }

    public static class ConfigValue<T> {
        private T value;

        ConfigValue(T value) {
            this.value = value;
        }

        public T get() {
            return value;
        }

        /** TACZ 的 TuningValues 会把默认值读出来做基准。 */
        public T getDefault() {
            return value;
        }

        public void set(T value) {
            this.value = value;
        }
    }

    public static final class BooleanValue extends ConfigValue<Boolean> {
        BooleanValue(boolean value) {
            super(value);
        }

        public boolean getAsBoolean() {
            return Boolean.TRUE.equals(get());
        }
    }

    public static final class IntValue extends ConfigValue<Integer> {
        IntValue(int value) {
            super(value);
        }

        public int getAsInt() {
            Integer value = get();
            return value == null ? 0 : value;
        }
    }

    public static final class FloatValue extends ConfigValue<Float> {
        FloatValue(float value) {
            super(value);
        }

        public float getAsFloat() {
            Float value = get();
            return value == null ? 0F : value;
        }
    }

    public static final class DoubleValue extends ConfigValue<Double> {
        DoubleValue(double value) {
            super(value);
        }

        public double getAsDouble() {
            Double value = get();
            return value == null ? 0D : value;
        }
    }

    public static final class EnumValue extends ConfigValue<Enum<?>> {
        EnumValue(Enum<?> value) {
            super(value);
        }
    }
}
