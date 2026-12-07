package net.fabricmc.loader.api;

/** 桩：Iris 的异常表会解析这个类型，缺了会让 IrisFabricHelpers 初始化失败。 */
public class VersionParsingException extends Exception {
    public VersionParsingException(String message) {
        super(message);
    }

    public VersionParsingException(String message, Throwable cause) {
        super(message, cause);
    }
}
