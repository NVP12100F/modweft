package net.fabricmc.api;

/** 桩：客户端入口。和 ModInitializer 一样，只是个约定。 */
public interface ClientModInitializer {

    void onInitializeClient();
}
