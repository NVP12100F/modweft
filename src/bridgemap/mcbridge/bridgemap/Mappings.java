package mcbridge.bridgemap;

import java.util.HashMap;
import java.util.Map;

/**
 * 一份映射表：intermediary 名字 -> 宿主（official/Mojmap）名字。
 *
 * 解析的是 Fabric 的 tiny v1 格式，就是 intermediary 文件用的那个：
 *
 *   v1<TAB>intermediary<TAB>official
 *   class<TAB>net/minecraft/class_310<TAB>net/minecraft/client/Minecraft
 *   <TAB>method<TAB>method_1551<TAB>()Lnet/minecraft/class_310;<TAB>runTick
 *   <TAB>field<TAB>field_1724<TAB>I<TAB>hungerLevel
 *
 * 关键点：**intermediary 的 method_/field_ 编号是全局唯一的**（不是每个类各自编号），
 * 所以这里可以做成三张扁平表，不需要"先知道类是哪个，再查这个类的方法"。
 * 真实 Connector 处理 Mojmap 时就没这么幸运，它是按类组织的，必须沿着继承链
 * 一路查上去才能确定子类重写的方法该叫什么。
 */
public final class Mappings {

    private final Map<String, String> classes = new HashMap<>();
    private final Map<String, String> methods = new HashMap<>();
    private final Map<String, String> fields = new HashMap<>();
    private String label = "(未命名)";

    public static Mappings fromTiny(String text) {
        Mappings m = new Mappings();
        for (String line : text.split("\n")) {
            if (line.isEmpty() || line.startsWith("v1")) {
                continue;
            }
            String[] f = line.split("\t", -1);
            if ("class".equals(f[0]) && f.length >= 3) {
                m.classes.put(f[1], f[2]);
            } else if (f[0].isEmpty() && f.length >= 4) {
                // 成员行以 TAB 开头，所以切出来的第一个字段必然是空串
                String kind = f[1];
                String name = f[2];
                String official = f[f.length - 1];
                if ("method".equals(kind)) {
                    m.methods.put(name, official);
                } else if ("field".equals(kind)) {
                    m.fields.put(name, official);
                }
            }
        }
        return m;
    }

    public Mappings label(String label) {
        this.label = label;
        return this;
    }

    public String label() {
        return label;
    }

    public boolean hasClass(String internalName) {
        return classes.containsKey(internalName);
    }

    public String classOf(String internalName) {
        return classes.get(internalName);
    }

    public String methodOf(String name) {
        return methods.get(name);
    }

    public String fieldOf(String name) {
        return fields.get(name);
    }

    public int classCount() {
        return classes.size();
    }

    public int methodCount() {
        return methods.size();
    }

    public int fieldCount() {
        return fields.size();
    }

    /**
     * 把描述符里出现的类名逐个换掉。
     *
     * 形如 {@code (Lnet/minecraft/class_310;I)Lnet/minecraft/class_2764;} 的描述符，
     * 真正需要换的是其中每一个 {@code L...;}。这一层最容易被漏掉：
     * 类名换了、方法名换了，但只要描述符里还留着旧类名，JVM 解析方法引用时
     * 依然找不到——报的是 NoSuchMethodError，而方法明明就在那儿。
     */
    public String descriptor(String desc) {
        StringBuilder sb = new StringBuilder(desc.length() + 16);
        int i = 0;
        while (i < desc.length()) {
            char c = desc.charAt(i);
            if (c == 'L') {
                int semi = desc.indexOf(';', i);
                if (semi < 0) {
                    sb.append(desc, i, desc.length());
                    break;
                }
                String cls = desc.substring(i + 1, semi);
                String mapped = classes.get(cls);
                sb.append('L').append(mapped != null ? mapped : cls).append(';');
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    @Override
    public String toString() {
        return "Mappings[" + label + " class=" + classes.size()
                + " method=" + methods.size() + " field=" + fields.size() + "]";
    }
}
