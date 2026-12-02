package mcbridge.bootprobe;

import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 把一份磁盘上的 class 字节直接 defineClass。
 * 配合 -Xverify:all 就能复现 JVM 在 redefineClasses 路径上的严格检查。
 */
public class FileDefine extends ClassLoader {

    FileDefine() {
        super(ClassLoader.getPlatformClassLoader());
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: FileDefine <classFile> <binaryName>");
            return;
        }
        byte[] bytes = Files.readAllBytes(Paths.get(args[0]));
        String name = args[1];
        System.out.println("[define] " + bytes.length + " bytes as " + name);
        try {
            new FileDefine().define(name, bytes);
            System.out.println("[define] OK");
        } catch (Throwable t) {
            System.out.println("[define] " + t.getClass().getName() + ": " + t.getMessage());
        }
    }

    private void define(String name, byte[] bytes) {
        defineClass(name, bytes, 0, bytes.length);
    }
}
