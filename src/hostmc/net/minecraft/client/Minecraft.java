package net.minecraft.client;

/**
 * 宿主这一侧的"真"类，用 official 名字。
 *
 * 它和 interstub 里的 net.minecraft.class_310 是同一个概念的两个名字：
 * 映射表负责把前者翻译成后者。
 *
 * 三个名字的长度都被故意安排过，用来证明常量池重写不是"原地替换"：
 *   类名   net/minecraft/class_310 (22) -> net/minecraft/client/Minecraft (30)  变长
 *   方法名 method_1551 (11)             -> runTick (7)                          变短
 *   字段名 field_1724 (10)              -> hungerLevel (11)                     变长
 */
public final class Minecraft {

    private static final Minecraft INSTANCE = new Minecraft();

    /** 映射自 field_1724。 */
    public int hungerLevel = 20;

    private Minecraft() {
    }

    /** 映射自 method_1551。 */
    public static Minecraft runTick() {
        return INSTANCE;
    }

    /** 映射自 method_1555。返回基本类型，描述符里不含类名。 */
    public static int tick() {
        return INSTANCE.hungerLevel;
    }
}
