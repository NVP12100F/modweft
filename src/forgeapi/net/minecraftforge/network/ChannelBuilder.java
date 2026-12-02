package net.minecraftforge.network;

import net.minecraft.resources.Identifier;

/** 最小网络通道构造器：只够让 GeckoLib 等 Mod 的静态初始化完成。 */
public class ChannelBuilder {
    public static ChannelBuilder named(Identifier id) {
        return new ChannelBuilder();
    }

    public ChannelBuilder networkProtocolVersion(int version) {
        return this;
    }

    public ChannelBuilder optionalServer() {
        return this;
    }

    public net.minecraftforge.network.payload.PayloadConnection payloadChannel() {
        return net.minecraftforge.network.payload.PayloadConnection.INSTANCE;
    }
}
