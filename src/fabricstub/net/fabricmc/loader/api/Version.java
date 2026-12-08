package net.fabricmc.loader.api;

/** 真 Fabric 的 Version 是 interface；除 getFriendlyString 外还要提供静态 parse 和比较。 */
public interface Version extends Comparable<Version> {
    String getFriendlyString();

    /**
     * TACZ 的 IrisCompat 静态初始化会调用
     * {@code Version.parse("1.7.0")}，字节码描述符要求这里存在静态方法。
     */
    static Version parse(String value) throws VersionParsingException {
        return SemanticVersion.parse(value);
    }
}
