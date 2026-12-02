package mcbridge.realprobe;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mcbridge.bridgemap.ClassFile;

/**
 * 在真实 Minecraft 的类上注入指令，再把改过的类真的加载起来执行。
 *
 * 靶子选 net.minecraft.ChatFormatting，因为它的 <clinit> 只依赖 JDK：
 *   values()        —— 无分支，验证"指令真的进去了、真的被执行了"
 *   getByCode(char) —— 两处跳转 + 循环，验证 StackMapTable 偏移修正
 *
 * 这是"真字节码注入"从模拟类跨到真类的那一步。
 */
public final class RealInjectProbe {

    private static final String ENTRY = "net/minecraft/ChatFormatting";
    private static final String CLASS_NAME = "net.minecraft.ChatFormatting";
    private static final String ARRAY_DESC = "()[Lnet/minecraft/ChatFormatting;";
    private static final String CODE_DESC = "(C)Lnet/minecraft/ChatFormatting;";
    private static final String RECORD_OWNER = "mcbridge/realprobe/Hook";
    private static final String RECORD_NAME = "record";
    private static final String RECORD_DESC = "(Ljava/lang/String;)V";

    public static void main(String[] args) throws Exception {
        String jarPath = args[0];
        Hook.clear();

        byte[] original = readClass(jarPath, ENTRY);
        if (original == null) {
            throw new IllegalStateException("jar 里找不到 " + ENTRY);
        }

        // 两次注入必须链式：injectHead 是纯函数，返回新的 class 字节，不改 this
        byte[] step1 = ClassFile.parse(original)
                .injectHead("values", ARRAY_DESC, "real:values",
                        RECORD_OWNER, RECORD_NAME, RECORD_DESC);
        byte[] step2 = ClassFile.parse(step1)
                .injectHead("getByCode", CODE_DESC, "real:getByCode",
                        RECORD_OWNER, RECORD_NAME, RECORD_DESC);

        System.out.println("原类字节   " + original.length);
        System.out.println("注入后字节 " + step2.length + "  (+" + (step2.length - original.length) + ")");
        System.out.println();

        java.nio.file.Path dumpDir = java.nio.file.Path.of("out/inj/net/minecraft");
        java.nio.file.Files.createDirectories(dumpDir);
        java.nio.file.Files.write(dumpDir.resolve("ChatFormatting.class"), step2);
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("out/orig/net/minecraft"));
        java.nio.file.Files.write(java.nio.file.Path.of("out/orig/net/minecraft/ChatFormatting.class"), original);

        RealLoader loader = new RealLoader(jarPath);
        loader.put(CLASS_NAME, step2);

        long t0 = System.nanoTime();
        Class<?> type = loader.loadClass(CLASS_NAME);
        System.out.println("类加载完成 " + type.getName() + "   (define 未抛 VerifyError)");

        System.out.println();
        System.out.println("  1. 调 values()");
        Object arr = type.getMethod("values").invoke(null);
        int len = java.lang.reflect.Array.getLength(arr);
        System.out.println("     数组长度 = " + len + "（应为 22）");
        System.out.println("     第一个 = " + java.lang.reflect.Array.get(arr, 0));
        System.out.println("     注入记录 = " + Hook.calls());

        Hook.clear();
        System.out.println();
        System.out.println("  2. 调 getByCode('c') —— 带两处跳转的那个");
        Object red = type.getMethod("getByCode", char.class).invoke(null, 'c');
        System.out.println("     getByCode('c') = " + red);
        System.out.println("     注入记录 = " + Hook.calls() + "（getByCode 内部又调了一次 values）");

        Hook.clear();
        System.out.println();
        System.out.println("  3. 调 getByCode('z') —— 走找不到的那条分支");
        Object none = type.getMethod("getByCode", char.class).invoke(null, 'z');
        System.out.println("     getByCode('z') = " + none);
        System.out.println("     注入记录 = " + Hook.calls());

        Hook.clear();
        System.out.println();
        System.out.println("  4. stripFormatting —— 也带分支");
        String stripped = (String) type.getMethod("stripFormatting", String.class)
                .invoke(null, "\u00a7cRed\u00a7r text");
        System.out.println("     输入 \"\u00a7cRed\u00a7r text\"  ->  \"" + stripped + "\"");
        System.out.println("     注入记录 = " + Hook.calls() + "（这个没注入，应为空）");

        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println();
        System.out.println("全程耗时 " + ms + " ms");
    }

    private static byte[] readClass(String jarPath, String entry) {
        try (ZipFile zf = new ZipFile(jarPath)) {
            ZipEntry e = zf.getEntry(entry + ".class");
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

    /** 只认预先放好的那个类，其余交给系统加载器（Hook 必须从系统加载器拿到同一份）。 */
    static final class RealLoader extends ClassLoader {

        private final String jarPath;
        private final Map<String, byte[]> prepared = new HashMap<>();

        RealLoader(String jarPath) {
            super(ClassLoader.getSystemClassLoader());
            this.jarPath = jarPath;
        }

        void put(String name, byte[] bytes) {
            prepared.put(name, bytes);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = prepared.remove(name);
            if (bytes == null) {
                bytes = readClass(jarPath, name.replace('.', '/'));
            }
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
