package mcbridge.meta;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;

/** Host transformer that runs the meta pipeline before Mixin. */
public final class MetaTransformer implements ClassFileTransformer {
    private final TransformerPipeline pipeline;
    private final AtomicLong changed = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    public MetaTransformer(TransformerPipeline pipeline) {
        this.pipeline = pipeline;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (className == null) return null;
        if ("net/minecraft/client/Minecraft".equals(className)) {
            System.err.println("[meta][mc] enter bytes=" + (classfileBuffer == null ? -1 : classfileBuffer.length)
                    + " redef=" + (classBeingRedefined != null)
                    + " loader=" + loader
                    + " thread=" + Thread.currentThread().getName());
            try {
                java.nio.file.Path dump = java.nio.file.Path.of(System.getProperty(
                        "mcbridge.gameDir", ".")).resolve("meta-mc-input.bin");
                java.nio.file.Files.write(dump, classfileBuffer);
                System.err.println("[meta][mc] dumped=" + dump + " hash="
                        + java.util.Arrays.hashCode(classfileBuffer));
            } catch (Throwable ignored) { }
        }
        try {
            byte[] out = pipeline.transform(className, classfileBuffer);
            if (out != null && out != classfileBuffer) {
                changed.incrementAndGet();
                return out;
            }
            return null;
        } catch (Throwable t) {
            failed.incrementAndGet();
            System.err.println("[meta] transform failed " + className + " bytes="
                    + (classfileBuffer == null ? -1 : classfileBuffer.length) + ": " + t);
            t.printStackTrace(System.err);
            return null;
        }
    }

    public long changedCount() {
        return changed.get();
    }

    public long failedCount() {
        return failed.get();
    }
}
