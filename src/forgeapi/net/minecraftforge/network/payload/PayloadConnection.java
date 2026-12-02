package net.minecraftforge.network.payload;

public interface PayloadConnection {
    PayloadConnection INSTANCE = new PayloadConnection() {
        @Override
        public PayloadProtocol play() {
            return PayloadProtocol.INSTANCE;
        }
    };

    PayloadProtocol play();
}
