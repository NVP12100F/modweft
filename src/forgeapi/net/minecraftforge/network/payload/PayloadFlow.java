package net.minecraftforge.network.payload;

import java.util.function.BiConsumer;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraftforge.network.Channel;

public interface PayloadFlow {
    PayloadFlow INSTANCE = new PayloadFlow() {
        @Override
        public Channel build() {
            return new Channel();
        }

        @Override
        public PayloadFlow add(CustomPacketPayload.Type<?> type, StreamCodec<?, ?> codec,
                               BiConsumer<?, ?> handler) {
            return this;
        }
    };

    Channel build();

    PayloadFlow add(CustomPacketPayload.Type<?> type, StreamCodec<?, ?> codec,
                    BiConsumer<?, ?> handler);
}
