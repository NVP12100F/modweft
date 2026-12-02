package mcbridge.realprobe;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mcbridge.bridgemap.ClassFile;

/**
 * 对真实 Minecraft 的每一个类，挑一个方法注入一条指令，然后 define 并让 JVM 解析方法表。
 *
 * 两遍做，原因有两个：
 *   1. 必须先把所有注入版本准备齐，再统一定义。否则解析签名时会把某个类
 *      以原版先加载进来，等轮到它注入时 defineClass 直接报 duplicate。
 *   2. 所有类必须由同一个 ClassLoader 定义。内部类一旦被拆到两个 loader 上，
 *      runtime package 就裂成两个，满屏 IllegalAccessError —— 那是测试的锅。
 */
public final class RealInjectSweep {

    private static final String OWNER = "mcbridge/realprobe/Hook";
    private static final String M_NAME = "record";
    private static final String M_DESC = "(Ljava/lang/String;)V";

    public static void main(String[] args) throws Exception {
        String jarPath = args[0];
        int limit = args.length > 1 ? Integer.parseInt(args[1]) : Integer.MAX_VALUE;

        Map<String, byte[]> injected = new LinkedHashMap<>();
        Map<String, String> targets = new LinkedHashMap<>();
        int scanned = 0;
        int noTarget = 0;
        int parseFail = 0;
        int injectFail = 0;

        // ---------------- 第一遍：准备好所有注入版本 ----------------
        try (ZipFile zf = new ZipFile(jarPath)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String entry = e.getName();
                if (!entry.endsWith(".class")) {
                    continue;
                }
                scanned++;
                if (injected.size() >= limit) {
                    continue;
                }

                byte[] bytes;
                try (InputStream in = zf.getInputStream(e)) {
                    bytes = in.readAllBytes();
                }

                ClassFile parsed;
                String[] target;
                try {
                    parsed = ClassFile.parse(bytes);
                    target = pickTarget(parsed);
                } catch (Throwable t) {
                    parseFail++;
                    continue;
                }
                if (target == null) {
                    noTarget++;
                    continue;
                }

                try {
                    byte[] rewritten = parsed.injectHead(target[0], target[1],
                            "sweep:" + target[0], OWNER, M_NAME, M_DESC);
                    if (rewritten == null) {
                        noTarget++;
                        continue;
                    }
                    String className = entry.substring(0, entry.length() - 6).replace('/', '.');
                    injected.put(className, rewritten);
                    targets.put(className, target[0] + " " + target[1]);
                } catch (Throwable t) {
                    injectFail++;
                }
            }
        }

        // ---------------- 第二遍：统一 define 并让 JVM 解析方法表 ----------------
        SweepLoader loader = new SweepLoader(jarPath, injected);

        int ok = 0;
        int formatError = 0;
        int verifyError = 0;
        int envMissing = 0;
        int otherFail = 0;
        Map<String, Integer> kinds = new TreeMap<>();
        List<String> formatSamples = new ArrayList<>();
        List<String> verifySamples = new ArrayList<>();
        List<String> otherSamples = new ArrayList<>();

        for (Map.Entry<String, byte[]> en : injected.entrySet()) {
            String name = en.getKey();
            try {
                loader.loadClass(name).getDeclaredMethods();
                ok++;
            } catch (NoClassDefFoundError err) {
                envMissing++;
            } catch (ClassFormatError err) {
                formatError++;
                addKind(kinds, err);
                if (formatSamples.size() < 15) {
                    formatSamples.add(name + "  [" + targets.get(name) + "]");
                }
            } catch (VerifyError err) {
                verifyError++;
                addKind(kinds, err);
                if (verifySamples.size() < 15) {
                    verifySamples.add(name + "  [" + targets.get(name) + "]");
                }
            } catch (Throwable t) {
                otherFail++;
                addKind(kinds, t);
                if (otherSamples.size() < 10) {
                    otherSamples.add(name + " :: " + t.getClass().getSimpleName());
                }
            }
        }

        System.out.println("扫过类数         " + scanned);
        System.out.println("待注入类数       " + injected.size());
        System.out.println("  无靶方法       " + noTarget);
        System.out.println("  解析失败       " + parseFail);
        System.out.println("  注入失败       " + injectFail);
        System.out.println();

        System.out.println("注入后通过       " + ok);
        System.out.println("ClassFormatError " + formatError);
        System.out.println("VerifyError      " + verifyError);
        System.out.println("缺外部库         " + envMissing);
        System.out.println("其它失败         " + otherFail);
        System.out.println();

        if (!kinds.isEmpty()) {
            System.out.println("失败类型（前 20 条）：");
            int shown = 0;
            for (Map.Entry<String, Integer> e : kinds.entrySet()) {
                if (shown++ >= 20) {
                    break;
                }
                System.out.println("  x" + e.getValue() + "  " + e.getKey());
            }
            System.out.println();
        }
        dump("ClassFormatError 样本", formatSamples);
        dump("VerifyError 样本", verifySamples);
        dump("其它失败样本", otherSamples);

        if (formatError == 0 && verifyError == 0) {
            System.out.println("所有被注入的真实类都通过了 JVM 的格式检查与字节码验证。");
        }
    }

    private static void dump(String title, List<String> samples) {
        if (samples.isEmpty()) {
            return;
        }
        System.out.println(title + "：");
        for (String s : samples) {
            System.out.println("  " + s);
        }
        System.out.println();
    }

    private static void addKind(Map<String, Integer> kinds, Throwable t) {
        String msg = String.valueOf(t.getMessage());
        int nl = msg.indexOf('\n');
        if (nl > 0) {
            msg = msg.substring(0, nl);
        }
        if (msg.length() > 90) {
            msg = msg.substring(0, 90);
        }
        kinds.merge(t.getClass().getSimpleName() + ": " + msg, 1, Integer::sum);
    }

    /** 挑一个能安全注入的方法：非 native、非 abstract、不是 <clinit> / <init>。 */
    private static String[] pickTarget(ClassFile cf) {
        for (String[] m : cf.methods()) {
            int flags = Integer.parseInt(m[2]);
            if ((flags & 0x0100) != 0 || (flags & 0x0400) != 0) {
                continue;
            }
            if ("<clinit>".equals(m[0]) || "<init>".equals(m[0])) {
                continue;
            }
            return new String[]{m[0], m[1]};
        }
        return null;
    }

    /** 所有类都由这一个加载器定义；没被注入的类原样从 jar 里读。 */
    static final class SweepLoader extends ClassLoader {

        private final String jarPath;
        private final Map<String, byte[]> injected;

        SweepLoader(String jarPath, Map<String, byte[]> injected) {
            super(ClassLoader.getSystemClassLoader());
            this.jarPath = jarPath;
            this.injected = injected;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = injected.get(name);
            if (bytes == null) {
                bytes = readFromJar(name);
            }
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }

        private byte[] readFromJar(String name) {
            String entry = name.replace('.', '/') + ".class";
            try (ZipFile zf = new ZipFile(jarPath)) {
                ZipEntry e = zf.getEntry(entry);
                if (e == null) {
                    return null;
                }
                try (InputStream in = zf.getInputStream(e)) {
                    return in.readAllBytes();
                }
            } catch (Exception e) {
                return null;
            }
        }
    }
}
