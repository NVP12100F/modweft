package mcbridge.bridgemap;

import mcbridge.shared.ClassTransformer;

import java.io.IOException;

/**
 * 把 intermediary 名字的字节码翻译成宿主名字，作为转换链上的一个环节。
 *
 * 这是 Connector 里真正让 Fabric 模组"活过来"的那一步：模组 jar 里的 class
 * 全是 {@code net/minecraft/class_310} 这种名字，宿主里根本没有这些类，
 * 不翻译就是 NoClassDefFoundError。
 *
 * 重映射必须分三层，缺一层都跑不起来（实验 8 逐层验证）：
 *   1. 类名      net/minecraft/class_310        -> net/minecraft/client/Minecraft
 *   2. 成员名    method_1551 / field_1724       -> runTick / hungerLevel
 *   3. 描述符    ()Lnet/minecraft/class_310;    -> ()Lnet/minecraft/client/Minecraft;
 *
 * 只做 1：NoSuchMethodError（类找得到，方法名还是旧的）
 * 做 1+2：NoSuchMethodError（方法名对了，但签名里还带着旧类名，签名不匹配）
 * 做 1+2+3：通
 */
public final class Remapper implements ClassTransformer {

    private final Mappings mappings;

    private volatile boolean remapClasses = true;
    private volatile boolean remapMembers = true;
    private volatile boolean remapDescriptors = true;

    private int rewritten;

    public Remapper(Mappings mappings) {
        this.mappings = mappings;
    }

    public Remapper(Mappings mappings, boolean classes, boolean members, boolean descriptors) {
        this.mappings = mappings;
        setLayers(classes, members, descriptors);
    }

    /** 实验里逐层开启，用来单独验证每一层的必要性。 */
    public void setLayers(boolean classes, boolean members, boolean descriptors) {
        this.remapClasses = classes;
        this.remapMembers = members;
        this.remapDescriptors = descriptors;
    }

    public int rewrittenClasses() {
        return rewritten;
    }

    public Mappings mappings() {
        return mappings;
    }

    @Override
    public byte[] transform(String className, byte[] original) {
        ClassFile cf;
        try {
            cf = ClassFile.parse(original);
        } catch (IllegalArgumentException e) {
            // 不是本层能处理的字节码（例如被别的转换器改成了非 class 结构），原样放行
            return null;
        }

        boolean changed = false;
        for (int i = 1; i < cf.constantPoolCount(); i++) {
            String raw = cf.utf8(i);
            if (raw == null) {
                continue;
            }
            String mapped = remapOne(raw);
            if (mapped != null && !mapped.equals(raw)) {
                cf.setUtf8(i, mapped);
                changed = true;
            }
        }

        if (!changed) {
            return null;
        }
        try {
            byte[] out = cf.toBytes();
            rewritten++;
            return out;
        } catch (IOException e) {
            // 绝不能静默失败：静默的话模组会以"NoSuchMethodError"之类的形式在别处崩，
            // 排查时看不出真正原因。改不动就在加载点直接炸出来。
            throw new IllegalStateException("重映射写出失败: " + className, e);
        }
    }

    /**
     * 判断一个常量池字符串属于哪一层并给出替换结果。
     * 返回 null 表示这个字符串与本映射表无关。
     */
    private String remapOne(String s) {
        // 方法/字段描述符：以 '(' 开头
        if (remapDescriptors && s.startsWith("(")) {
            return mappings.descriptor(s);
        }
        // 类名（内部名形式，不带 L 和 ;）
        if (remapClasses && mappings.hasClass(s)) {
            return mappings.classOf(s);
        }
        // 单个成员名
        if (remapMembers) {
            String byMethod = mappings.methodOf(s);
            if (byMethod != null) {
                return byMethod;
            }
            String byField = mappings.fieldOf(s);
            if (byField != null) {
                return byField;
            }
        }
        // 单独出现的类型描述符：Ljava/lang/String; 或 [Lfoo/Bar;
        if (remapDescriptors && (s.startsWith("L") || s.startsWith("["))
                && s.indexOf(';') > 0) {
            return mappings.descriptor(s);
        }
        return null;
    }
}
