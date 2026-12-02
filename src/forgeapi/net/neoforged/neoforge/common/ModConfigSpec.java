package net.neoforged.neoforge.common;

import net.neoforged.fml.config.IConfigSpec;

public class ModConfigSpec implements IConfigSpec {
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

        public Builder translation(String key) {
            return this;
        }

        public Builder worldRestart() {
            return this;
        }

        public BooleanValue define(String path, boolean defaultValue) {
            return new BooleanValue(defaultValue);
        }

        /**
         * Twilight Forest Re26 通过 ForgeConfigAPIPort 的 NeoForge 兼容层
         * 调这个原始 Object 重载。真实实现会按默认值类型选 codec；
         * 这里只需要保留默认值，供入口构造配置字段。
         */
        public ConfigValue define(String path, Object defaultValue) {
            return new ConfigValue(defaultValue);
        }

        public EnumValue defineEnum(String path, Enum<?> defaultValue) {
            return new EnumValue(defaultValue);
        }

        public ConfigValue defineListAllowEmpty(String path, java.util.List<?> defaultValue,
                                                java.util.function.Supplier<?> newElement,
                                                java.util.function.Predicate<?> validator) {
            return new ConfigValue(defaultValue);
        }

        public DoubleValue defineInRange(String path, double defaultValue, double min, double max) {
            return new DoubleValue(defaultValue);
        }

        public IntValue defineInRange(String path, int defaultValue, int min, int max) {
            return new IntValue(defaultValue);
        }

        public ModConfigSpec build() {
            return new ModConfigSpec();
        }
    }

    public static final class ConfigValue {
        private final Object value;

        ConfigValue(Object value) {
            this.value = value;
        }

        public Object get() {
            return value;
        }
    }

    public static final class EnumValue {
        private final Enum<?> value;

        EnumValue(Enum<?> value) {
            this.value = value;
        }

        public Object get() {
            return value;
        }
    }

    public static final class BooleanValue {
        private final boolean value;

        BooleanValue(boolean value) {
            this.value = value;
        }

        public Object get() {
            return value;
        }

        public boolean getAsBoolean() {
            return value;
        }
    }

    public static final class DoubleValue {
        private final double value;

        DoubleValue(double value) {
            this.value = value;
        }

        public Object get() {
            return value;
        }

        public double getAsDouble() {
            return value;
        }
    }

    public static final class IntValue {
        private final int value;

        IntValue(int value) {
            this.value = value;
        }

        public Object get() {
            return value;
        }

        public int getAsInt() {
            return value;
        }
    }
}

