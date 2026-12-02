package mcbridge.realprobe;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mcbridge.bridgemap.ClassFile;

/**
 * 拿真实 Minecraft 的全部 class 压一遍 ClassFile。
 *
 * 只做两件事：能不能 parse、parse 完能不能原样吐回去。
 * 任何一处解析假设错了，这里就会成片地崩 —— 比任何模拟类都诚实。
 */
public final class RealProbe {

    public static void main(String[] args) throws Exception {
        String jarPath = args[0];

        int total = 0;
        int ok = 0;
        int identical = 0;
        int empty = 0;
        Map<String, Integer> failureKinds = new TreeMap<>();
        List<String> samples = new ArrayList<>();

        try (ZipFile zf = new ZipFile(jarPath)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                total++;
                byte[] bytes;
                try (InputStream in = zf.getInputStream(e)) {
                    bytes = in.readAllBytes();
                }
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] rebuilt = cf.toBytes();
                    if (rebuilt.length == 0) {
                        empty++;
                        failureKinds.merge("rebuilt 长度为 0", 1, Integer::sum);
                        if (samples.size() < 15) {
                            samples.add(name);
                        }
                        continue;
                    }
                    ok++;
                    if (Arrays.equals(bytes, rebuilt)) {
                        identical++;
                    }
                } catch (Throwable t) {
                    String kind = t.getClass().getSimpleName() + ": " + t.getMessage();
                    failureKinds.merge(kind, 1, Integer::sum);
                    if (samples.size() < 15) {
                        samples.add(name);
                    }
                }
            }
        }

        System.out.println("总类数     " + total);
        System.out.println("解析成功   " + ok);
        System.out.println("字节一致   " + identical + "   (重建后与原文件逐字节相同)");
        System.out.println("解析失败   " + (total - ok - empty));
        System.out.println("重建为空   " + empty);
        System.out.println();

        if (!failureKinds.isEmpty()) {
            System.out.println("失败类型：");
            for (Map.Entry<String, Integer> e : failureKinds.entrySet()) {
                System.out.println("  x" + e.getValue() + "  " + e.getKey());
            }
            System.out.println();
            System.out.println("样本：");
            for (String s : samples) {
                System.out.println("  " + s);
            }
        } else if (identical == total) {
            System.out.println("全部类：原始字节 == 重建字节。");
        }
    }
}
