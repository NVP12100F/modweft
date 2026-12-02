package mcbridge.realprobe;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.nio.file.Path;

import mcbridge.bridgemap.ClassFile;

/**
 * 对真实 Minecraft 的每一个类试一次 TAIL 注入，然后让 JVM 逐个解析结果。
 *
 * 只挑签名是 ()V 的非构造方法：TAIL 只在 RETURN 结尾时成立，
 * 其它 return 指令到达时栈上有返回值，往它前面塞调用会让栈形对不上。
 */
public final class RealTailSweep {

    private RealTailSweep() {}

    public static void main(String[] args) throws Exception {
        Path jar = Path.of(args[0]);

        Map<String, byte[]> injected = new LinkedHashMap<>();
        List<String> targets = new ArrayList<>();
        int scanned = 0;

        try (ZipFile zf = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.endsWith(".class") || n.contains("module-info")) {
                    continue;
                }
                scanned++;
                byte[] bytes;
                try (var in = zf.getInputStream(e)) {
                    bytes = in.readAllBytes();
                }
                ClassFile cf;
                try {
                    cf = ClassFile.parse(bytes);
                } catch (Throwable t) {
                    continue;
                }
                String chosen = null;
                for (String[] m : cf.methods()) {
                    if ("()V".equals(m[1]) && !m[0].startsWith("<")) {
                        chosen = m[0];
                        break;
                    }
                }
                if (chosen == null) {
                    continue;
                }
                byte[] out;
                try {
                    out = ClassFile.parse(bytes).injectTail(chosen, "()V", "tail:" + n,
                            "mcbridge/realprobe/Hook", "record", "(Ljava/lang/String;)V");
                } catch (Throwable t) {
                    continue;
                }
                if (out != null) {
                    // defineClass 要的是点分二进制名，jar 里的是斜杠路径
                    injected.put(n.substring(0, n.length() - 6).replace('/', '.'), out);
                    targets.add(n + "#" + chosen);
                }
            }
        }

        System.out.println("扫过类数   " + scanned);
        System.out.println("可 TAIL 注入 " + injected.size());

        TailLoader loader = new TailLoader(injected);
        int ok = 0;
        int cfe = 0;
        int ve = 0;
        int missing = 0;
        int other = 0;
        Throwable firstCfe = null;
        Throwable firstVe = null;
        Throwable firstMissing = null;
        for (Map.Entry<String, byte[]> en : injected.entrySet()) {
            try {
                loader.define(en.getKey(), en.getValue());
                ok++;
            } catch (ClassFormatError x) {
                cfe++;
                if (firstCfe == null) {
                    firstCfe = x;
                }
            } catch (VerifyError x) {
                ve++;
                if (firstVe == null) {
                    firstVe = x;
                }
            } catch (NoClassDefFoundError x) {
                missing++;
                if (firstMissing == null) {
                    firstMissing = x;
                    System.out.println("首个缺库发生在: " + en.getKey());
                }
            } catch (Throwable x) {
                other++;
            }
        }
        System.out.println("定义成功   " + ok);
        System.out.println("格式错误   " + cfe);
        System.out.println("验证错误   " + ve);
        System.out.println("缺外部库   " + missing);
        System.out.println("其它       " + other);
        if (firstCfe != null) {
            System.out.println("首个格式错: " + firstCfe);
        }
        if (firstVe != null) {
            System.out.println("首个验证错: " + firstVe);
        }
        if (firstMissing != null) {
            System.out.println("首个缺库错: " + firstMissing);
            Throwable c = firstMissing.getCause();
            if (c != null) {
                System.out.println("  原因: " + c);
            }
        }
        for (int i = 0; i < Math.min(6, targets.size()); i++) {
            System.out.println("  样例 " + targets.get(i));
        }
    }

    /** 所有类由同一个 loader 定义，避免重复定义和跨 loader 的包隔离问题。 */
    static final class TailLoader extends ClassLoader {

        private final Map<String, byte[]> bytes;

        TailLoader(Map<String, byte[]> bytes) {
            super(ClassLoader.getSystemClassLoader());
            this.bytes = bytes;
        }

        void define(String name, byte[] b) {
            defineClass(name, b, 0, b.length);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] b = bytes.get(name);
            if (b == null) {
                return super.findClass(name);
            }
            return defineClass(name, b, 0, b.length);
        }
    }

    /** 注入的指令最终调到这里。 */
    public static final class Hook {
        private Hook() {}

        public static void record(String marker) {
            PrintStream out = System.out;
            out.println("[tail] " + marker);
        }
    }
}
