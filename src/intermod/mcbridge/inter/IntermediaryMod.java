package mcbridge.inter;

/**
 * 扮演一个用 intermediary 名字编译的 Fabric 模组。
 *
 * 它没有 import 任何 mcbridge 的类，也不知道宿主把游戏类叫什么。
 * 真实 Fabric 模组就是这样：全部引用 net/minecraft/class_xxx、method_xxxx，
 * 至于运行时这些名字存不存在，是加载器（Connector）的责任。
 *
 * 四个名字（一个类 + 一个方法 + 一个字段 + 一处描述符）全都要被翻译，
 * 少翻译任何一个，init() 都会在字节码解析阶段抛错。
 */
public final class IntermediaryMod {

    /** 执行结果写在这里，驱动通过反射读。 */
    public static String result = "(未执行)";

    public static void init() {
        net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
        result = "mc=" + (mc == null ? "null" : "ok") + " hunger=" + mc.field_1724;
    }

    /**
     * 第二个入口：只调一个返回基本类型的方法。
     *
     * 它的描述符是 ()I，里面不含任何类名。这样"成员名层"就能被单独观察，
     * 不会像 init() 那样被描述符里残留的类名提前打断。
     */
    public static void initClean() {
        result = "clean=" + net.minecraft.class_310.method_1555();
    }
}
