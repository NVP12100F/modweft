package net.neoforged.neoforge.network.handling;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public interface IPayloadHandler {
    void handle(CustomPacketPayload payload, IPayloadContext context);
}
