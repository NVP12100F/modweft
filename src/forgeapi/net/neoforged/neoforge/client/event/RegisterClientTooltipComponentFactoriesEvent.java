package net.neoforged.neoforge.client.event;

public class RegisterClientTooltipComponentFactoriesEvent {
    public RegisterClientTooltipComponentFactoriesEvent() {
    }

    public <T> void register(Class<T> type, java.util.function.Function<T, ?> factory) {
    }
}
