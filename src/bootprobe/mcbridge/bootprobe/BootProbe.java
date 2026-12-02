package mcbridge.bootprobe;

import mcbridge.bridgemap.ClassFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 离线验 BootProbe：对 26.3 里真的 net/minecraft/server/Bootstrap.class 做注入，
 * 立刻 defineClass 看 JVM 是否接受。
 *
 * 存在的理由：在游戏里试一次要两分钟，而且类定义错误埋在 latest.log 里；
 * ClassFormatError 是格式层面的检查，defineClass 当场就会报，
 * 所以完全不需要把整个游戏拖起来。
 */
public class BootProbe {

    private static final String TARGET = "net.minecraft.server.Bootstrap";
    private static final String ENTRY = "net/minecraft/server/Bootstrap.class";
    private static final String METHOD = "bootStrap";
    private static final String DESC = "()V";

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: BootProbe <jar>");
            return;
        }
        byte[] orig = readEntry(args[0], ENTRY);
        if (orig == null) {
            System.out.println("[probe] entry not found: " + ENTRY);
            return;
        }
        System.out.println("[probe] raw " + orig.length + " bytes");

        check("raw", orig);

        byte[] head = inject(orig, "HEAD", "probe-head", "head");
        dump("head", head);
        check("head", head);

        byte[] tail = inject(orig, "TAIL", "probe-tail", "tail");
        dump("tail", tail);
        check("tail", tail);

        // 链式：先 HEAD 再 TAIL —— 游戏里就是这两条一起生效
        if (head != null) {
            byte[] both = inject(head, "TAIL", "probe-tail", "tail");
            dump("both", both);
            check("head+tail", both);
        }
    }

    private static void dump(String tag, byte[] bytes) {
        if (bytes == null) {
            return;
        }
        try {
            java.nio.file.Path p = java.nio.file.Paths.get("out", "bootprobe", tag + ".class");
            java.nio.file.Files.createDirectories(p.getParent());
            java.nio.file.Files.write(p, bytes);
        } catch (IOException e) {
            System.out.println("[probe] dump " + tag + " failed: " + e);
        }
    }

    private static byte[] inject(byte[] input, String at, String marker, String name) {
        try {
            ClassFile cf = ClassFile.parse(input);
            byte[] out = "HEAD".equals(at)
                    ? cf.injectHead(METHOD, DESC, marker,
                            "mcbridge/bootprobe/BootProbe", name, "()V")
                    : cf.injectTail(METHOD, DESC, marker,
                            "mcbridge/bootprobe/BootProbe", name, "()V");
            System.out.println("[probe] " + at + " -> "
                    + (out == null ? "null" : out.length + " bytes"));
            return out;
        } catch (Throwable t) {
            System.out.println("[probe] " + at + " threw " + t);
            return null;
        }
    }

    private static void check(String tag, byte[] bytes) {
        if (bytes == null) {
            System.out.println("[probe] " + tag + ": skipped");
            return;
        }
        try {
            new Definer(bytes).define();
            System.out.println("[probe] " + tag + ": DEFINE OK  (" + bytes.length + " bytes)");
        } catch (ClassFormatError e) {
            System.out.println("[probe] " + tag + ": ClassFormatError -> " + e.getMessage());
        } catch (Throwable t) {
            System.out.println("[probe] " + tag + ": " + t.getClass().getSimpleName()
                    + " -> " + t.getMessage());
        }
    }

    private static byte[] readEntry(String jarPath, String entryName) throws IOException {
        try (ZipFile zf = new ZipFile(jarPath)) {
            ZipEntry e = zf.getEntry(entryName);
            if (e == null) {
                return null;
            }
            try (InputStream in = zf.getInputStream(e)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }
    }

    static class Definer extends ClassLoader {
        private final byte[] bytes;

        Definer(byte[] bytes) {
            super(ClassLoader.getPlatformClassLoader());
            this.bytes = bytes;
        }

        void define() {
            defineClass(TARGET, bytes, 0, bytes.length);
        }
    }

    /** 给注入序列当被调用方，必须是静态 ()V。 */
    public static void head() {
        System.out.println("[probe] head marker");
    }

    public static void tail() {
        System.out.println("[probe] tail marker");
    }
}
