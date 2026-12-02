package mcbridge.regbridge;

/**
 * Fabric 模组看到的注册门面。
 *
 * 真实 Connector 的做法：Fabric API 的那几个类不进模组 classpath，
 * 由连接器提供同名同签名的实现。模组调 register() 时，实际进的是连接器的桥，
 * 不是 Fabric 的注册表 —— 模组自己看不出来。
 *
 * 返回值的语义必须原样保留：Fabric 的 register 返回传进去的那个对象，
 * 模组常拿它继续用（设属性、建 BlockItem 之类）。所以桥也返回原值，
 * 哪怕这一刻它还没真的进注册表。
 */
public final class FabricRegistry {

    public static final RegistryKey<Object> BLOCKS = new RegistryKey<>("minecraft:block");
    public static final RegistryKey<Object> ITEMS = new RegistryKey<>("minecraft:item");

    private FabricRegistry() {}

    public static <T> T register(RegistryKey<T> key, Identifier id, T value) {
        RegistryBridge.active().capture(key.id(), id.toString(), value);
        return value;
    }

    /**
     * 查注册表。这里只查宿主已经收下的条目，不含还在待注册区里的。
     * 所以刚 register 完立刻 get 会拿到 null —— 桥下真实存在的一处语义差。
     */
    public static Object get(RegistryKey<?> key, Identifier id) {
        return RegistryBridge.active().lookup(key.id(), id.toString());
    }
}
