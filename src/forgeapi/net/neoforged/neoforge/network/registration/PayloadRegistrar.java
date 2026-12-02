package net.neoforged.neoforge.network.registration;

import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.neoforge.network.handling.IPayloadHandler;

public class PayloadRegistrar {
    public PayloadRegistrar versioned(String version) {
        return this;
    }

    public PayloadRegistrar optional() {
        return this;
    }

    public PayloadRegistrar playToClient(CustomPacketPayload.Type<?> type, StreamCodec<?, ?> codec, IPayloadHandler handler) {
        return this;
    }

    public PayloadRegistrar playToServer(CustomPacketPayload.Type<?> type, StreamCodec<?, ?> codec, IPayloadHandler handler) {
        return this;
    }
}
