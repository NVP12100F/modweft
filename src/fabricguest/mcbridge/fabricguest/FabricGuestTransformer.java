package mcbridge.fabricguest;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicInteger;

import org.objectweb.asm.ClassReader;

/**
 * Phase 0.5 的 guest transformer：证明 ModWeft 可以在 Fabric Knot 启动后，
 * 从独立 jar / 独立 classloader 挂入一个带 ASM 的 transformer，
 * 而不把 ASM 放进 Fabric 的 system classpath。
 *
 * <p>这里只读取 Minecraft 类名，不修改字节码。真正的 FabricAdapter
 * 会在这个位置上接入 AW、Mixin 配置和 Fabric patch。</p>
 */
public final class FabricGuestTransformer implements ClassFileTransformer {
    private final AtomicInteger total = new AtomicInteger();
    private final AtomicInteger minecraft = new AtomicInteger();

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer)
            throws IllegalClassFormatException {
        total.incrementAndGet();
        if (className == null || !className.startsWith("net/minecraft/")) {
            return null;
        }

        int n = minecraft.incrementAndGet();
        if (n <= 8) {
            try {
                String realName = new ClassReader(classfileBuffer).getClassName();
                System.out.println("[fabric-guest] saw " + realName
                        + " loader=" + (loader == null ? "bootstrap" : loader.getClass().getName())
                        + " bytes=" + classfileBuffer.length);
            } catch (Throwable t) {
                System.out.println("[fabric-guest] read failed for " + className + ": " + t);
            }
        }
        return null;
    }

    public int totalClasses() {
        return total.get();
    }

    public int minecraftClasses() {
        return minecraft.get();
    }
}
