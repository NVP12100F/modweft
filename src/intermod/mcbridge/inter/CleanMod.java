package mcbridge.inter;

/**
 * 第二个模组类，专门用来把"成员名层"单独隔出来观察。
 *
 * 它只引用一个返回 int 的 intermediary 方法：
 *   invokestatic net/minecraft/class_310.method_1555:()I
 *
 * 和 IntermediaryMod 的关键区别：**它没有任何一处把 class_310 当作类型使用**
 * （没有局部变量、没有字段、没有返回值接收）。这样"类名层"能不能翻、
 * "成员名层"能不能翻，两件事才分得开。
 *
 * 为什么要拆成两个类而不是同一个类里的两个方法：JVM 在 defineClass 时会
 * 验证整个类的每一条方法，只要有一条方法引用了不存在的类，**整个类都加载不了**，
 * 与调用哪条方法无关。这个发现在实验里已被固定成断言。
 */
public final class CleanMod {

    public static String result = "(未执行)";

    public static void init() {
        result = "clean=" + net.minecraft.class_310.method_1555();
    }
}
