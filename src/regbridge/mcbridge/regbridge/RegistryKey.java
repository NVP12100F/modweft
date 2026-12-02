package mcbridge.regbridge;

/** 注册表本身的名字，等价于 Fabric 的 RegistryKey。 */
public record RegistryKey<T>(String id) {
}
