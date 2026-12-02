package net.minecraftforge.network.payload;

public interface PayloadProtocol {
    PayloadProtocol INSTANCE = new PayloadProtocol() {
        @Override
        public Object bidirectional() {
            return PayloadFlow.INSTANCE;
        }

        @Override
        public Object clientbound() {
            return PayloadFlow.INSTANCE;
        }

        @Override
        public Object serverbound() {
            return PayloadFlow.INSTANCE;
        }
    };

    Object bidirectional();

    Object clientbound();

    Object serverbound();
}
