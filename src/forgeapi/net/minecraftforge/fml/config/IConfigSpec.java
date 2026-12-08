package net.minecraftforge.fml.config;

public interface IConfigSpec {

    /**
     * ForgeConfigAPIPort 的 ConfigRegistryImpl.register 会先查这个；
     * 我们的配置只在内存里保留默认值，没有接真实文件，所以视为空。
     */
    default boolean isEmpty() {
        return true;
    }
}
