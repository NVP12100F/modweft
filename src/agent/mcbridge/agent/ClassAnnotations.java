package mcbridge.agent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 class 字节里读注解：只要 @Mixin / @Inject / @At 这三样。
 *
 * 为什么不引 ASM：这个 agent 的全部本事就是"自己看懂 class 文件再写回去"，
 * 引一个 ASM 进来反而会把这条线的价值搞没。而这三样注解的形状是固定的，
 * 手写一个只认识它们的读取器，两百行就够。
 *
 * 注解的保留级别是 CLASS（Sponge Mixin 就是这么标的），所以它们落在
 * RuntimeInvisibleAnnotations 里 —— 两个属性名都要认，只读 Visible 会全部读空。
 */
public final class ClassAnnotations {

    private ClassAnnotations() {}

    /** 一条 @Inject。 */
    public static final class Inject {
        public final String method;       // 声明里的目标方法，可能带描述符
        public final String at;           // HEAD / TAIL / RETURN / INVOKE
        public final String target;       // at=INVOKE 时的被调方法："Lowner;name(desc)ret"
        public final int ordinal;         // at 的 ordinal；-1 表示全部
        public final String handler;      // 处理方法名
        public final String handlerDesc;  // 处理方法的描述符

        Inject(String method, String at, String target, int ordinal, String handler, String handlerDesc) {
            this.method = method;
            this.at = at;
            this.target = target;
            this.ordinal = ordinal;
            this.handler = handler;
            this.handlerDesc = handlerDesc;
        }

        @Override
        public String toString() {
            return handler + handlerDesc + " @ " + at + " " + method;
        }
    }

    /** 一条 @Redirect：把目标方法里的某次调用改写成处理方法。 */
    public static final class Redirect {
        public final String method;        // @Redirect 所在的目标方法
        public final String at;            // INVOKE / FIELD
        public final String targetOwner;   // 被改写的那条调用：owner/name/desc
        public final String targetName;
        public final String targetDesc;
        public final String handler;       // 处理方法名
        public final String handlerDesc;

        Redirect(String method, String at, String targetOwner, String targetName, String targetDesc,
                 String handler, String handlerDesc) {
            this.method = method;
            this.at = at;
            this.targetOwner = targetOwner;
            this.targetName = targetName;
            this.targetDesc = targetDesc;
            this.handler = handler;
            this.handlerDesc = handlerDesc;
        }
    }

    /** 一条 @ModifyArg：只改目标调用里的某一个参数。 */
    public static final class ModifyArg {
        public final String method;
        public final String targetOwner;
        public final String targetName;
        public final String targetDesc;
        public final int index;
        public final String handler;
        public final String handlerDesc;

        ModifyArg(String method, String targetOwner, String targetName, String targetDesc,
                  int index, String handler, String handlerDesc) {
            this.method = method;
            this.targetOwner = targetOwner;
            this.targetName = targetName;
            this.targetDesc = targetDesc;
            this.index = index;
            this.handler = handler;
            this.handlerDesc = handlerDesc;
        }
    }

    /** 一条 @Accessor：把 mixin 接口里的静态 getter 指向目标类的静态字段。 */
    public static final class Accessor {
        public final String method;
        public final String methodDesc;
        public final String field;

        Accessor(String method, String methodDesc, String field) {
            this.method = method;
            this.methodDesc = methodDesc;
            this.field = field;
        }
    }

    /** "Lowner;field:I" / "owner.field:I" -> {owner,name,desc}。 */
    public static String[] parseFieldTarget(String target) {
        if (target == null) {
            return null;
        }
        String s = target.trim();
        if (s.startsWith("L")) {
            s = s.substring(1);
        }
        int sep = s.indexOf(';');
        if (sep < 0) {
            sep = s.indexOf('.');
        }
        if (sep <= 0) {
            return null;
        }
        String owner = s.substring(0, sep).replace('.', '/');
        String rest = s.substring(sep + 1);
        int colon = rest.indexOf(':');
        if (colon <= 0 || colon + 1 >= rest.length()) {
            return null;
        }
        return new String[]{owner, rest.substring(0, colon), rest.substring(colon + 1)};
    }

    /** 一条 @Invoker：mixin 接口方法指向目标类的实例方法。 */
    public static final class Invoker {
        public final String method;
        public final String methodDesc;
        public final String target;

        Invoker(String method, String methodDesc, String target) {
            this.method = method;
            this.methodDesc = methodDesc;
            this.target = target;
        }
    }

    /** 一个 mixin 类的全部信息。 */
    public static final class Info {
        public final List<String> targets = new ArrayList<>();
        public final List<Inject> injections = new ArrayList<>();
        public final List<Redirect> redirects = new ArrayList<>();
        public final List<ModifyArg> modifyArgs = new ArrayList<>();
        public final List<Accessor> accessors = new ArrayList<>();
        public final List<Invoker> invokers = new ArrayList<>();
        public final List<String> unsupported = new ArrayList<>();
        /** @Shadow 字段：{名字, 描述符}。 */
        public final List<String[]> shadowFields = new ArrayList<>();
        /** @Shadow 方法（通常 abstract）：{名字, 描述符}。 */
        public final List<String[]> shadowMethods = new ArrayList<>();
        /** Forge / NeoForge 的 @Mod("id")：类级注解，可能多个。 */
        public final List<String> modIds = new ArrayList<>();
    }

    public static Info read(byte[] bytes) {
        Reader r = new Reader(bytes);
        Info info = new Info();
        r.skipClassHeader();               // magic / version / constant pool / 类头 / 接口
        r.readFields(info);
        r.readMethods(info);
        r.readClassAnnotations(info);
        return info;
    }

    /** "Lowner;name(desc)ret" 或 "owner.name(desc)ret" -> {owner,name,desc}。 */
    public static String[] parseInvokeTarget(String target) {
        if (target == null) {
            return null;
        }
        String s = target.trim();
        if (s.startsWith("L")) {
            s = s.substring(1);
        }
        int sep = s.indexOf(';');
        if (sep < 0) {
            sep = s.indexOf('.');
        }
        if (sep <= 0) {
            return null;
        }
        String owner = s.substring(0, sep).replace('.', '/');
        String rest = s.substring(sep + 1);
        int paren = rest.indexOf('(');
        if (paren <= 0) {
            return null;
        }
        return new String[]{owner, rest.substring(0, paren), rest.substring(paren)};
    }

    // ---- 读取器 --------------------------------------------------------

    private static final class Reader {
        private final byte[] b;
        private int p;
        private int cpCount;
        private String[] utf8;
        private int[] classNameIndex;
        private int[] intConst;
        private long[] longConst;

        Reader(byte[] bytes) {
            this.b = bytes;
        }

        void skipClassHeader() {
            p = 8;                                    // magic(4) + minor(2) + major(2)
            cpCount = u2();
            utf8 = new String[cpCount];
            classNameIndex = new int[cpCount];
            intConst = new int[cpCount];
            longConst = new long[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1();
                switch (tag) {
                    case 1 -> {                       // Utf8
                        int len = u2();
                        utf8[i] = new String(b, p, len, StandardCharsets.UTF_8);
                        p += len;
                    }
                    case 7 -> classNameIndex[i] = u2();   // Class
                    case 8, 16, 19, 20 -> p += 2;         // String / MethodType / Module / Package
                    case 15 -> p += 3;                    // MethodHandle
                    case 3 -> {                       // Integer：注解的 ordinal 就在这里
                        longConst[i] = 0;
                        intConst[i] = u4();
                    }
                    case 4 -> p += 4;                     // Float
                    case 5 -> {                       // Long 占两个槽
                        int hi = u4();
                        int lo = u4();
                        longConst[i] = ((long) hi << 32) | (lo & 0xFFFFFFFFL);
                        i++;
                    }
                    case 6 -> {                       // Double 占两个槽
                        p += 8;
                        i++;
                    }
                    case 9, 10, 11, 12, 17, 18 -> p += 4;
                    default -> throw new IllegalStateException("bad cp tag " + tag + " at " + i);
                }
            }
            p += 6;                                   // access / this / super
            int ifaces = u2();
            p += ifaces * 2;
        }

        void skipFields() {
            int count = u2();
            for (int i = 0; i < count; i++) {
                p += 6;
                skipAttributes();
            }
        }

        /** 读字段：只关心带 @Shadow 的那些（名字 + 描述符）。 */
        void readFields(Info info) {
            int count = u2();
            for (int i = 0; i < count; i++) {
                p += 2;                                // access
                String name = utf8[u2()];
                String desc = utf8[u2()];
                boolean shadow = false;
                int attrs = u2();
                for (int a = 0; a < attrs; a++) {
                    String attr = utf8[u2()];
                    int len = u4();
                    int end = p + len;
                    if ("RuntimeVisibleAnnotations".equals(attr)
                            || "RuntimeInvisibleAnnotations".equals(attr)) {
                        if (hasShadowAnnotation()) {
                            shadow = true;
                        }
                    }
                    p = end;
                }
                if (shadow) {
                    info.shadowFields.add(new String[]{name, desc});
                }
            }
        }

        /** 当前注解表里有没有 @Shadow；读完整个表，别把游标留在半路。 */
        private boolean hasShadowAnnotation() {
            boolean found = false;
            int n = u2();
            for (int i = 0; i < n; i++) {
                String type = utf8[u2()];
                Map<String, Object> values = readPairs();
                if (nameEquals(type, "org/spongepowered/asm/mixin/Shadow")) {
                    found = true;
                }
            }
            return found;
        }

        void readMethods(Info info) {
            int count = u2();
            for (int i = 0; i < count; i++) {
                p += 2;                                // access
                String name = utf8[u2()];
                String desc = utf8[u2()];
                int attrs = u2();
                for (int a = 0; a < attrs; a++) {
                    String attr = utf8[u2()];
                    int len = u4();
                    int end = p + len;
                    if ("RuntimeVisibleAnnotations".equals(attr)
                            || "RuntimeInvisibleAnnotations".equals(attr)) {
                        readAnnotations(info, name, desc);
                    }
                    p = end;
                }
            }
        }
        void readClassAnnotations(Info info) {
            int attrs = u2();
            for (int a = 0; a < attrs; a++) {
                String attr = utf8[u2()];
                int len = u4();
                int end = p + len;
                if ("RuntimeVisibleAnnotations".equals(attr)
                        || "RuntimeInvisibleAnnotations".equals(attr)) {
                    readAnnotations(info, null, null);
                }
                p = end;
            }
        }

        /** 一个注解表；name == null 表示这是类级注解，否则是方法级。 */
        private void readAnnotations(Info info, String methodName, String methodDesc) {
            int n = u2();
            for (int i = 0; i < n; i++) {
                String type = utf8[u2()];
                Map<String, Object> values = readPairs();
                if (nameEquals(type, "org/spongepowered/asm/mixin/Mixin")) {
                    collectTargets(info, values);
                } else if (nameEquals(type, "net/minecraftforge/fml/common/Mod")
                        || nameEquals(type, "net/neoforged/fml/common/Mod")) {
                    Object v = values.get("value");
                    if (v instanceof String s && !s.isEmpty()) {
                        info.modIds.add(s);
                    }
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/injection/Inject")) {
                    collectInject(info, values, methodName, methodDesc);
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/injection/Redirect")) {
                    collectRedirect(info, values, methodName, methodDesc);
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/injection/ModifyArg")) {
                    collectModifyArg(info, values, methodName, methodDesc);
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/gen/Accessor")) {
                    Object v = values.get("value");
                    if (v instanceof String s && !s.isEmpty() && methodName != null) {
                        info.accessors.add(new Accessor(methodName, methodDesc, s));
                    }
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/gen/Invoker")) {
                    Object v = values.get("value");
                    if (v instanceof String s && !s.isEmpty() && methodName != null) {
                        info.invokers.add(new Invoker(methodName, methodDesc, s));
                    }
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/Shadow")) {
                    if (methodName != null) {
                        info.shadowMethods.add(new String[]{methodName, methodDesc});
                    }
                } else if (nameEquals(type, "org/spongepowered/asm/mixin/Overwrite")
                        || nameEquals(type, "org/spongepowered/asm/mixin/injection/ModifyVariable")
                        || nameEquals(type, "org/spongepowered/asm/mixin/injection/ModifyConstant")
                        || nameEquals(type, "org/spongepowered/asm/mixin/injection/ModifyArgs")) {
                    info.unsupported.add("@" + type.substring(type.lastIndexOf('/') + 1)
                            + " on " + (methodName == null ? "<class>" : methodName));
                }
            }
        }

        private Map<String, Object> readPairs() {
            int pairs = u2();
            Map<String, Object> out = new LinkedHashMap<>();
            for (int i = 0; i < pairs; i++) {
                String key = utf8[u2()];
                out.put(key, readValue());
            }
            return out;
        }

        private Object readValue() {
            int tag = u1();
            switch (tag) {
                case 's', 'e', 'c' -> {                 // String / enum 常量名 / class 描述符
                    return utf8[u2()];
                }
                case 'B', 'C', 'I', 'J', 'S', 'Z' -> {
                    int idx = u2();
                    if (idx <= 0 || idx >= cpCount) {
                        return null;
                    }
                    if (tag == 'J') {
                        return Long.valueOf(longConst[idx]);
                    }
                    return Integer.valueOf(intConst[idx]);
                }
                case 'D', 'F' -> {
                    u2();
                    return null;
                }
                case '@' -> {
                    u2();                                // type 索引，这里不需要
                    return readPairs();
                }
                case '[' -> {
                    int n = u2();
                    List<Object> list = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) {
                        list.add(readValue());
                    }
                    return list;
                }
                default -> throw new IllegalStateException("bad element tag " + tag);
            }
        }

        private void collectTargets(Info info, Map<String, Object> values) {
            Object targets = values.get("targets");
            for (Object o : flatten(targets)) {
                if (o instanceof String s && !s.isEmpty()) {
                    info.targets.add(s.replace('.', '/'));
                }
            }
            Object value = values.get("value");
            for (Object o : flatten(value)) {
                if (o instanceof String descriptor) {
                    info.targets.add(descriptorToInternal(descriptor));
                }
            }
        }

        private void collectInject(Info info, Map<String, Object> values,
                                   String methodName, String methodDesc) {
            Object at = values.get("at");
            String point = "HEAD";
            String target = null;
            int ordinal = -1;
            Object first = at instanceof List<?> list && !list.isEmpty() ? list.get(0) : at;
            if (first instanceof Map<?, ?> m) {
                if (m.get("value") instanceof String s) {
                    point = s;
                }
                if (m.get("target") instanceof String s) {
                    target = s;
                }
                if (m.get("ordinal") instanceof Number n) {
                    ordinal = n.intValue();
                }
            }
            for (Object o : flatten(values.get("method"))) {
                if (o instanceof String s && !s.isEmpty()) {
                    info.injections.add(new Inject(s, point, target, ordinal, methodName, methodDesc));
                }
            }
        }

        /**
         * @Redirect(method=..., at=@At(value="INVOKE", target="Lowner;name(desc)ret"))。
         * target 写成 "owner.name" 或 "Lowner;name(...)" 两种都认。
         */
        private void collectRedirect(Info info, Map<String, Object> values,
                                     String methodName, String methodDesc) {
            Object at = values.get("at");
            Object first = at instanceof List<?> list && !list.isEmpty() ? list.get(0) : at;
            String point = "HEAD";
            String target = null;
            if (first instanceof Map<?, ?> m) {
                if (m.get("value") instanceof String s) {
                    point = s;
                }
                if (m.get("target") instanceof String s) {
                    target = s;
                }
            }
            if (target == null) {
                info.unsupported.add("@Redirect 没写 at.target on " + methodName);
                return;
            }
            if (!"INVOKE".equals(point) && !"FIELD".equals(point)) {
                info.unsupported.add("@Redirect at=" + point + "（只实现 INVOKE / FIELD）");
                return;
            }
            String[] ref = "FIELD".equals(point)
                    ? ClassAnnotations.parseFieldTarget(target)
                    : ClassAnnotations.parseInvokeTarget(target);
            if (ref == null) {
                info.unsupported.add("@Redirect target 解析失败: " + target);
                return;
            }
            for (Object o : flatten(values.get("method"))) {
                if (o instanceof String s && !s.isEmpty()) {
                    info.redirects.add(new Redirect(s, point, ref[0], ref[1], ref[2],
                            methodName, methodDesc));
                }
            }
        }

        /** @ModifyArg(method=..., at=@At(value="INVOKE", target="..."), index=n)。 */
        private void collectModifyArg(Info info, Map<String, Object> values,
                                      String methodName, String methodDesc) {
            Object at = values.get("at");
            Object first = at instanceof List<?> list && !list.isEmpty() ? list.get(0) : at;
            String point = "HEAD";
            String target = null;
            int index = 0;
            if (first instanceof Map<?, ?> m) {
                if (m.get("value") instanceof String s) {
                    point = s;
                }
                if (m.get("target") instanceof String s) {
                    target = s;
                }
                if (m.get("index") instanceof Number n) {
                    index = n.intValue();
                }
            }
            if (target == null) {
                info.unsupported.add("@ModifyArg 没写 at.target on " + methodName);
                return;
            }
            if (!"INVOKE".equals(point)) {
                info.unsupported.add("@ModifyArg at=" + point + "（只实现 INVOKE）");
                return;
            }
            String[] ref = ClassAnnotations.parseInvokeTarget(target);
            if (ref == null) {
                info.unsupported.add("@ModifyArg target 解析失败: " + target);
                return;
            }
            for (Object o : flatten(values.get("method"))) {
                if (o instanceof String s && !s.isEmpty()) {
                    info.modifyArgs.add(new ModifyArg(s, ref[0], ref[1], ref[2], index,
                            methodName, methodDesc));
                }
            }
        }

        private static List<Object> flatten(Object o) {
            List<Object> out = new ArrayList<>();
            if (o instanceof List<?> list) {
                out.addAll(list);
            } else if (o != null) {
                out.add(o);
            }
            return out;
        }

        private static String descriptorToInternal(String descriptor) {
            String s = descriptor;
            if (s.startsWith("L") && s.endsWith(";")) {
                s = s.substring(1, s.length() - 1);
            }
            return s;
        }

        private boolean nameEquals(String type, String wanted) {
            String t = descriptorToInternal(type);
            return t.equals(wanted);
        }

        private void skipAttributes() {
            int n = u2();
            for (int i = 0; i < n; i++) {
                u2();
                int len = u4();
                p += len;
            }
        }

        private int u1() {
            return b[p++] & 0xFF;
        }

        private int u2() {
            int v = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
            p += 2;
            return v;
        }

        private int u4() {
            int v = ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                    | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
            p += 4;
            return v;
        }
    }
}
