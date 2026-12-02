package net.minecraft;

/**
 * 编译期的假类，只为让"intermediary 视角"的模组能编译通过。
 *
 * 它永远不会被加载——运行时只有宿主那份重命名后的类（net.minecraft.client.Minecraft）。
 * 这正是真实 Fabric 模组的处境：编译时有中介名，运行时中介名不存在。
 */
public final class class_310 {

    public int field_1724;

    public static class_310 method_1551() {
        return null;
    }

    /** 返回基本类型，描述符是 ()I —— 里面不含任何类名。 */
    public static int method_1555() {
        return 0;
    }
}
