package net.neoforged.fml;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.language.SimpleModInfo;

/**
 * 单模信息容器。真实实现是抽象类、由 FML 为每个模组创建一个子类；
 * ModWeft 直接建成可用实例，ModList 里一人一个。
 */
public class ModContainer {
    /** 老代码会直接摸这个静态字段，保留一个占位实例。 */
    public static final ModContainer INSTANCE = new ModContainer();

    protected final String modId;
    protected final String namespace;
    protected final IModInfo modInfo;

    /** 无参构造：给老桩代码和 INSTANCE 用，模组 id 取系统属性里的"当前模组"。 */
    public ModContainer() {
        this(new SimpleModInfo(System.getProperty("mcbridge.currentMod", "mcbridge"), "ModWeft", "0.1.24"));
    }

    public ModContainer(IModInfo modInfo) {
        this.modInfo = modInfo;
        this.modId = modInfo == null ? "mcbridge" : modInfo.getModId();
        this.namespace = modId;
    }

    public final String getModId() {
        return modId;
    }

    public final String getNamespace() {
        return namespace;
    }

    public IModInfo getModInfo() {
        return modInfo;
    }

    public Object getMod() {
        return null;
    }

    public IEventBus getEventBus() {
        return net.neoforged.neoforge.common.NeoForge.EVENT_BUS;
    }

    public void registerConfig(ModConfig.Type type, IConfigSpec spec) {
    }

    public void registerConfig(ModConfig.Type type, IConfigSpec spec, String fileName) {
    }

    public void registerExtensionPoint(Class<?> point, IExtensionPoint extension) {
    }
}