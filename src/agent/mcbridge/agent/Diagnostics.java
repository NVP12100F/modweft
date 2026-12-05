package mcbridge.agent;

import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 排障用的旁路记录器。三件事：
 *
 * 1. 缺类：类被转换时顺便看一遍常量池，凡是引用了桩命名空间、但当前 loader 找不到的类，
 *    当场打一行“缺哪个、谁在用、来自哪个 jar”。这比事后在崩溃日志里捞
 *    NoClassDefFoundError 快得多，也解释了“为什么这个 mod 一加载就死”。
 * 2. 补丁计数：每个类被改了几次、字节数变化多少，供诊断报告统计。
 * 3. 未捕获异常：真挂了的时候把 NoClassDefFoundError / NoSuchMethodError 之类
 *    翻译成“缺什么、在哪、谁引用的”，再接回原来的 handler。
 *
 * 诊断模式（-Dmcbridge.diagnose=1）额外落一份 logs/modweft-diagnose.txt：
 * 每个加载器认了哪些 mod、补丁了哪些类、mixin 失败清单、缺类清单。
 * 进程被强杀时 shutdown hook 不会跑，所以报告由后台线程每 10 秒刷新一次。
 *
 * 这一层必须是“只读观察者”：任何异常都自己吞掉，绝不影响正常加载。
 */
public final class Diagnostics {

    private Diagnostics() {}

    /** 桩命名空间：这些包下的类本该由 mcbridge-stubs.jar 或真实前置库提供。 */
    private static final byte[][] STUB_PREFIXES = {
            "net/fabricmc/".getBytes(StandardCharsets.US_ASCII),
            "net/minecraftforge/".getBytes(StandardCharsets.US_ASCII),
            "net/neoforged/".getBytes(StandardCharsets.US_ASCII),
            "org/spongepowered/".getBytes(StandardCharsets.US_ASCII),
            "com/llamalad7/".getBytes(StandardCharsets.US_ASCII),
    };

    private static final boolean ON = truthy(System.getProperty("mcbridge.diagnose"));
    private static final int PRINT_LIMIT = 40;
    private static final int REF_LIMIT = 6;
    private static final int PATCH_LIST_LIMIT = 400;

    /** className -> 来源（mods/foo.jar 这种短路径）。用来把栈帧翻译成“哪个 mod”。 */
    private static final Map<String, String> SOURCES = new ConcurrentHashMap<>();
    /** className -> {补丁次数, 字节增量} */
    private static final Map<String, int[]> PATCHED = new ConcurrentHashMap<>();
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    /** 缺类 -> 引用者集合（"com/foo/Bar <- mods/foo.jar"）。 */
    private static final Map<String, Set<String>> MISSING = new ConcurrentHashMap<>();
    private static final Set<String> PRINTED = ConcurrentHashMap.newKeySet();
    private static final Set<String> SCANNED = ConcurrentHashMap.newKeySet();
    /** loader -> (类名 -> 是否可见)，避免反复做 jar 查找。loader 用弱键，别拖住类加载器。 */
    private static final Map<ClassLoader, Map<String, Boolean>> PRESENT =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final AtomicLong BYTES_IN = new AtomicLong();
    private static final AtomicLong BYTES_OUT = new AtomicLong();
    private static final AtomicLong SCAN_FAILURES = new AtomicLong();

    private static volatile Path reportPath;
    private static volatile Thread refresher;

    public static boolean enabled() {
        return ON;
    }

    static boolean truthy(String v) {
        if (v == null) {
            return false;
        }
        String s = v.trim();
        return s.equals("1") || s.equalsIgnoreCase("true") || s.equalsIgnoreCase("yes")
                || s.equalsIgnoreCase("on");
    }

    private static String gameDir() {
        return System.getProperty("mcbridge.gameDir", System.getProperty("user.dir"));
    }

    /** premain 里调用一次：装未捕获异常解释器；诊断模式下再起一个定时落盘线程。 */
    public static void boot(Instrumentation inst) {
        try {
            Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                try {
                    explain(e, t);
                } catch (Throwable ignored) {
                }
                if (prev != null) {
                    prev.uncaughtException(t, e);
                } else {
                    System.err.print("Exception in thread \"" + t.getName() + "\" ");
                    e.printStackTrace();
                }
            });
        } catch (Throwable t) {
            System.out.println("[agent] diagnostics handler skipped: " + t);
        }
        if (!ON) {
            return;
        }
        try {
            Path p = Paths.get(gameDir(), "logs", "modweft-diagnose.txt");
            reportPath = p;
            // 第一次落盘交给定时线程：premain 这一刻 ModLoader 还没扫完，
            // 现在就去拿快照等于提前初始化 ModLoader，会破坏“先装转换器再扫模组”的顺序。
            Thread th = new Thread(() -> {
                while (true) {
                    try {
                        Thread.sleep(10_000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    writeNow();
                }
            }, "mcbridge-diagnose");
            th.setDaemon(true);
            refresher = th;
            th.start();
            Runtime.getRuntime().addShutdownHook(new Thread(Diagnostics::writeNow,
                    "mcbridge-diagnose-shutdown"));
            System.out.println("[agent] diagnose -> " + p + " (refreshed every 10s)");
        } catch (Throwable t) {
            System.out.println("[agent] diagnose init failed: " + t);
        }
    }

    /** 每个被转换的类都记一条来源，供异常栈归属用。 */
    public static void noteClass(String className, ProtectionDomain domain) {
        if (className == null) {
            return;
        }
        try {
            if (!SEEN.add(className)) {
                return;
            }
            String src = sourceOf(domain);
            if (src != null) {
                SOURCES.put(className, src);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void notePatch(String className, int before, int after) {
        try {
            int[] v = PATCHED.computeIfAbsent(className, k -> new int[2]);
            synchronized (v) {
                v[0]++;
                v[1] += after - before;
            }
            BYTES_IN.addAndGet(before);
            BYTES_OUT.addAndGet(after);
        } catch (Throwable ignored) {
        }
    }

    private static String sourceOf(ProtectionDomain domain) {
        try {
            if (domain == null || domain.getCodeSource() == null
                    || domain.getCodeSource().getLocation() == null) {
                return null;
            }
            Path p = Paths.get(domain.getCodeSource().getLocation().toURI());
            Path parent = p.getParent();
            String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
            if (Files.isDirectory(p)) {
                // 开发期 class 目录：显示最后两级，够认出是哪个模块
                return parent == null ? name : parent.getFileName() + "/" + name;
            }
            return parent == null ? name : parent.getFileName() + "/" + name;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 看一遍常量池，报告“引用了桩命名空间但当前 loader 找不到”的类。
     * 只在字节里出现桩前缀时才解析常量池，普通类就是一次字节扫描。
     */
    public static void scanReferences(ClassLoader loader, String className, byte[] bytes,
                                      ProtectionDomain domain) {
        if (bytes == null || bytes.length < 32 || className == null) {
            return;
        }
        if (className.startsWith("mcbridge/") || className.startsWith("java/")) {
            return;
        }
        // 宿主自己的类不会引用 Fabric/Forge 的桩 —— 原版 26.3 里一万多个
        // net/minecraft 类扫一遍要一秒，跳过它们不影响任何诊断结论。
        if (className.startsWith("net/minecraft/") || className.startsWith("com/mojang/")) {
            return;
        }
        if (!SCANNED.add(className)) {
            return;
        }
        try {
            if (!containsAnyPrefix(bytes)) {
                return;
            }
            ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
            String src = SOURCES.get(className);
            if (src == null) {
                src = sourceOf(domain);
            }
            for (String ref : classRefs(bytes)) {
                if (ref.startsWith("[")) {
                    continue;
                }
                // Mixin 的 @ModifyArgs / lambda 合成类在目标类转换后才动态定义，
                // 不能按“jar 里没有”判成缺失依赖。
                if (ref.startsWith("org/spongepowered/asm/synthetic/")) {
                    continue;
                }
                String prefix = stubPrefixOf(ref);
                if (prefix == null) {
                    continue;
                }
                if (isPresent(cl, ref)) {
                    continue;
                }
                recordMissing(ref, className, src);
            }
        } catch (Throwable t) {
            // 解析器只应该在极端畸形字节上失败；静默降级，别拖累加载
            if (SCAN_FAILURES.incrementAndGet() <= 3) {
                System.out.println("[agent] missing-class scan skipped for " + className + ": " + t);
            }
        }
    }

    private static boolean containsAnyPrefix(byte[] bytes) {
        // 单趟扫描：只有首字节撞上 n / o / c 才做完整比较。
        // 全量扫一遍 26.3 的 1.1 万个类大约几十毫秒，比五次 indexOf 快一个量级。
        for (int i = 0, n = bytes.length; i < n; i++) {
            byte c = bytes[i];
            if (c == 'n') {
                if (startsWith(bytes, i, STUB_PREFIXES[0])
                        || startsWith(bytes, i, STUB_PREFIXES[1])
                        || startsWith(bytes, i, STUB_PREFIXES[2])) {
                    return true;
                }
            } else if (c == 'o') {
                if (startsWith(bytes, i, STUB_PREFIXES[3])) {
                    return true;
                }
            } else if (c == 'c') {
                if (startsWith(bytes, i, STUB_PREFIXES[4])) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] hay, int at, byte[] needle) {
        if (at + needle.length > hay.length) {
            return false;
        }
        for (int j = 0; j < needle.length; j++) {
            if (hay[at + j] != needle[j]) {
                return false;
            }
        }
        return true;
    }

    private static String stubPrefixOf(String ref) {
        for (byte[] p : STUB_PREFIXES) {
            String s = new String(p, StandardCharsets.US_ASCII);
            if (ref.startsWith(s)) {
                return s;
            }
        }
        return null;
    }

    /** 桩 jar 里的类名。bootstrap 追加进来的类 getResource 找不到，只能靠这份清单认。 */
    private static final Set<String> KNOWN_STUBS = ConcurrentHashMap.newKeySet();

    /** premain 里登记 stubs jar 的内容，供 isPresent 判断。 */
    public static void registerStubJar(Path jar) {
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (n.endsWith(".class")) {
                    KNOWN_STUBS.add(n.substring(0, n.length() - 6));
                }
            }
        } catch (Throwable t) {
            System.out.println("[agent] stub index skipped: " + t);
        }
    }

    private static boolean isPresent(ClassLoader cl, String name) {
        if (KNOWN_STUBS.contains(name)) {
            return true;
        }
        Map<String, Boolean> cache;
        synchronized (PRESENT) {
            cache = PRESENT.computeIfAbsent(cl, k -> new ConcurrentHashMap<>());
        }
        Boolean cached = cache.get(name);
        if (cached != null) {
            return cached;
        }
        boolean ok;
        try {
            ok = cl.getResource(name + ".class") != null;
        } catch (Throwable t) {
            ok = false;
        }
        cache.put(name, ok);
        return ok;
    }

    private static void recordMissing(String ref, String className, String src) {
        Set<String> refs = MISSING.computeIfAbsent(ref, k -> Collections.synchronizedSet(
                new LinkedHashSet<>()));
        boolean added;
        synchronized (refs) {
            if (refs.size() >= REF_LIMIT) {
                return;
            }
            added = refs.add(className + " <- " + (src == null ? "?" : src));
        }
        if (!added) {
            return;
        }
        if (PRINTED.size() >= PRINT_LIMIT) {
            if (PRINTED.add(ref + "#overflow")) {
                System.out.println("[agent][missing] ... more than " + PRINT_LIMIT
                        + " missing classes, see logs/modweft-diagnose.txt");
            }
            return;
        }
        if (PRINTED.add(ref)) {
            System.out.println("[agent][missing] " + ref
                    + "  <- " + className + " (" + (src == null ? "?" : src) + ")"
                    + "  [not on classpath; add a stub or ship the dependency]");
        }
    }

    /** 把致命错误翻译成“缺什么/谁在用”。没命中就什么也不打。 */
    public static void explain(Throwable e, Thread t) {
        try {
            Set<String> reported = new LinkedHashSet<>();
            Throwable cur = e;
            for (int depth = 0; cur != null && depth < 8; depth++, cur = cur.getCause()) {
                String cls = cur.getClass().getName();
                String msg = cur.getMessage();
                String target = null;
                String kind = null;
                boolean stubHint = false;
                if ("java.lang.NoClassDefFoundError".equals(cls)) {
                    if (msg != null && msg.startsWith("Could not initialize class ")) {
                        kind = "class initialization failed";
                        target = msg.substring("Could not initialize class ".length());
                    } else {
                        kind = "missing class";
                        target = msg;
                        stubHint = true;
                    }
                } else if ("java.lang.ClassNotFoundException".equals(cls)) {
                    kind = "missing class";
                    target = msg;
                    stubHint = true;
                } else if ("java.lang.NoSuchMethodError".equals(cls)) {
                    kind = "missing method";
                    target = ownerOf(msg);
                } else if ("java.lang.NoSuchFieldError".equals(cls)) {
                    kind = "missing field";
                    target = ownerOf(msg);
                } else if ("java.lang.IllegalAccessError".equals(cls)
                        || "java.lang.IncompatibleClassChangeError".equals(cls)) {
                    kind = "access/signature mismatch";
                    target = ownerOf(msg);
                }
                if (kind == null) {
                    continue;
                }
                String internal = target == null ? null : target.replace('.', '/');
                if (internal != null && !reported.add(internal)) {
                    // NoClassDefFoundError 的 cause 链里还有一条 ClassNotFoundException，
                    // 同一个缺类只报一次，别把日志刷成两遍。
                    continue;
                }
                System.err.println("[agent][diag] " + kind + " on thread " + t.getName()
                        + ": " + (target == null ? msg : target));
                if (internal != null) {
                    String src = SOURCES.get(internal);
                    if (src != null) {
                        System.err.println("[agent][diag]   declared in " + src);
                    }
                    Set<String> refs = MISSING.get(internal);
                    if (refs != null) {
                        synchronized (refs) {
                            for (String r : refs) {
                                System.err.println("[agent][diag]   referenced by " + r);
                            }
                        }
                    }
                    if (stubHint && isStubName(internal)) {
                        System.err.println("[agent][diag]   hint: not in mcbridge-stubs.jar;"
                                + " add a stub class or install the real library");
                    }
                }
                printFrames(cur, 5);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean isStubName(String internal) {
        return stubPrefixOf(internal) != null;
    }

    private static String ownerOf(String msg) {
        if (msg == null) {
            return null;
        }
        int paren = msg.indexOf('(');
        String head = paren < 0 ? msg : msg.substring(0, paren);
        int dot = head.lastIndexOf('.');
        if (dot > 0) {
            return head.substring(0, dot);
        }
        return head;
    }

    private static void printFrames(Throwable e, int limit) {
        StackTraceElement[] st = e.getStackTrace();
        int printed = 0;
        for (StackTraceElement f : st) {
            String c = f.getClassName();
            if (c.startsWith("java.") || c.startsWith("javax.") || c.startsWith("jdk.")
                    || c.startsWith("sun.") || c.startsWith("mcbridge.")) {
                continue;
            }
            System.err.println("[agent][diag]   at " + c + "." + f.getMethodName()
                    + "(" + (f.getFileName() == null ? "?" : f.getFileName())
                    + ":" + f.getLineNumber() + ")");
            if (++printed >= limit) {
                break;
            }
        }
    }

    /** 诊断模式下把当前快照写到 logs/modweft-diagnose.txt。 */
    public static void writeNow() {
        Path out = reportPath;
        if (!ON || out == null) {
            return;
        }
        try {
            List<String> lines = new ArrayList<>();
            lines.add("ModWeft diagnose report");
            lines.add("time      : " + java.time.LocalDateTime.now().withNano(0));
            lines.add("java      : " + System.getProperty("java.version")
                    + " (" + System.getProperty("java.vendor") + ")");
            lines.add("os        : " + System.getProperty("os.name") + " "
                    + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
            lines.add("game dir  : " + gameDir());
            lines.add("classes   : " + SEEN.size() + " seen, " + PATCHED.size() + " patched, "
                    + (BYTES_OUT.get() - BYTES_IN.get()) + " bytes net change");
            lines.add("");
            lines.add("== mods ==");
            appendMods(lines);
            lines.add("");
            lines.add("== patches ==");
            List<String> names = new ArrayList<>(PATCHED.keySet());
            Collections.sort(names);
            int shown = 0;
            for (String n : names) {
                int[] v = PATCHED.get(n);
                if (v == null) {
                    continue;
                }
                int count;
                int deltaBytes;
                synchronized (v) {
                    count = v[0];
                    deltaBytes = v[1];
                }
                String delta = (deltaBytes >= 0 ? "+" : "") + deltaBytes;
                lines.add("  " + n + "  x" + count + "  " + delta + " bytes");
                if (++shown >= PATCH_LIST_LIMIT) {
                    lines.add("  ... " + (names.size() - shown) + " more");
                    break;
                }
            }
            if (names.isEmpty()) {
                lines.add("  (none)");
            }
            lines.add("");
            lines.add("== mixins ==");
            appendMixinStats(lines);
            lines.add("");
            lines.add("== missing classes ==");
            if (MISSING.isEmpty()) {
                lines.add("  (none)");
            } else {
                List<String> keys = new ArrayList<>(MISSING.keySet());
                Collections.sort(keys);
                for (String k : keys) {
                    lines.add("  " + k);
                    Set<String> refs = MISSING.get(k);
                    synchronized (refs) {
                        for (String r : refs) {
                            lines.add("    <- " + r);
                        }
                    }
                }
            }
            if (SCAN_FAILURES.get() > 0) {
                lines.add("");
                lines.add("scan failures: " + SCAN_FAILURES.get());
            }
            Files.createDirectories(out.getParent());
            Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable t) {
            // 报告写不出去不能影响游戏
        }
    }

    private static void appendMods(List<String> lines) {
        try {
            List<String[]> mods = ModLoader.modSnapshot();
            if (mods.isEmpty()) {
                lines.add("  (none)");
                return;
            }
            String lastPlatform = null;
            for (String[] m : mods) {
                // {platform, id, version, jar}
                if (!m[0].equals(lastPlatform)) {
                    lastPlatform = m[0];
                    lines.add("  [" + lastPlatform + "]");
                }
                lines.add("    " + m[1] + (m[2].isEmpty() ? "" : " " + m[2]) + "  -> " + m[3]);
            }
        } catch (Throwable t) {
            lines.add("  (loader snapshot unavailable: " + t + ")");
        }
    }

    private static void appendMixinStats(List<String> lines) {
        try {
            int[] s = ModLoader.mixinStats();
            lines.add("  " + s[0] + " target class(es), " + s[1] + " hook(s), "
                    + s[2] + " redirect site(s), " + s[3] + " modifyarg site(s), "
                    + s[4] + " interface bridge(s)");
            List<String> problems = ModLoader.problemSnapshot();
            lines.add("  problems: " + problems.size());
            for (String p : problems) {
                lines.add("    - " + p);
            }
        } catch (Throwable t) {
            lines.add("  (mixin stats unavailable: " + t + ")");
        }
    }

    /** 常量池里的 CONSTANT_Class 名字。手写解析，避免依赖 JDK 版本里的 classfile API。 */
    static List<String> classRefs(byte[] b) {
        List<String> out = new ArrayList<>();
        try {
            if (b.length < 10) {
                return out;
            }
            int p = 8;
            int cpCount = u2(b, p);
            p += 2;
            String[] utf8 = new String[cpCount];
            int[] classIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xff;
                switch (tag) {
                    case 1: {
                        int len = u2(b, p);
                        p += 2;
                        if (len <= 8192) {
                            utf8[i] = new String(b, p, len, StandardCharsets.UTF_8);
                        }
                        p += len;
                        break;
                    }
                    case 7:
                        classIdx[i] = u2(b, p);
                        p += 2;
                        break;
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        p += 2;
                        break;
                    case 15:
                        p += 3;
                        break;
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++; // long/double 占两个槽
                        break;
                    default:
                        return out;
                }
                if (p > b.length) {
                    return out;
                }
            }
            for (int i = 1; i < cpCount; i++) {
                if (classIdx[i] > 0 && classIdx[i] < cpCount && utf8[classIdx[i]] != null) {
                    out.add(utf8[classIdx[i]]);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xff) << 8) | (b[p + 1] & 0xff);
    }
}
