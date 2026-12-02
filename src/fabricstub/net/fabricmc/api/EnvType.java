package net.fabricmc.api;

/**
 * 最小 EnvType 桩。Twilight Forest Re26 的入口会调用
 * FabricLoader.getEnvironmentType() 来判断客户端/服务端分支。
 * 这里只区分 CLIENT / SERVER，不做更多语义。
 */
public enum EnvType {
    CLIENT,
    SERVER
}
