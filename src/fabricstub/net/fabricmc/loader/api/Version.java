package net.fabricmc.loader.api;

/** 真 Fabric 的 Version 是 interface；Sodium 只调 getFriendlyString。 */
public interface Version {
    String getFriendlyString();
}
