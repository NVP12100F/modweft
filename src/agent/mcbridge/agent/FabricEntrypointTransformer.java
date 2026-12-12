package mcbridge.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Runs after Mixin and before MainTransformer.
 *
 * <p>{@code main} entrypoints run from the head of {@code
 * BuiltInRegistries.freeze()}, after vanilla registries are filled and before
 * they become immutable.  {@code client} entrypoints must run after {@code
 * options} is assigned (Sodium reads it) but before the GPU window.  The
 * ModWeft Mixin already injects a {@code setFullscreen} callback at exactly
 * that point; its method entry has an empty operand stack, so hooking it leaves
 * Minecraft's StackMapTable untouched.
 */
final class FabricEntrypointTransformer implements ClassFileTransformer {
    private static final String TARGET = "net/minecraft/client/Minecraft";
    private static final String CALLBACK_DESC =
            "(Lnet/minecraft/client/main/GameConfig;Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        if (!TARGET.equals(className) || classfileBuffer == null) return null;
        if (Boolean.getBoolean("mcbridge.meta.skip.fabric.entrypoint")) return null;
        try {
            java.nio.file.Path dumpDir = java.nio.file.Path.of(System.getProperty(
                    "mcbridge.gameDir", "."));
            java.nio.file.Files.write(dumpDir.resolve("meta-mc-mixin.bin"), classfileBuffer);
            ClassReader reader = new ClassReader(classfileBuffer);
            ClassNode node = new ClassNode();
            reader.accept(node, ClassReader.EXPAND_FRAMES);

            int injected = 0;
            for (MethodNode method : node.methods) {
                if (!method.name.endsWith("$setFullscreen") || !CALLBACK_DESC.equals(method.desc)) {
                    continue;
                }
                InsnList hook = new InsnList();
                hook.add(new LdcInsnNode("agent:fabric-entrypoints"));
                hook.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                        "mcbridge/agent/Hook", "metaClientConstructed",
                        "()V", false));
                method.instructions.insert(hook);
                injected++;
            }
            if (injected == 0) {
                System.out.println("[meta] Fabric client entrypoint hook: setFullscreen callback not found");
                return null;
            }

            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    if (type1.equals(type2)) return type1;
                    return "java/lang/Object";
                }
            };
            node.accept(writer);
            byte[] output = writer.toByteArray();
            java.nio.file.Files.write(dumpDir.resolve("meta-mc-out.bin"), output);
            System.out.println("[meta] injected Fabric client entrypoint hook into Minecraft.<init>"
                    + " sites=" + injected + " bytes=" + classfileBuffer.length + " -> "
                    + output.length);
            return output;
        } catch (Throwable t) {
            System.out.println("[meta] Fabric client entrypoint injection failed: " + t);
            t.printStackTrace(System.out);
            return null;
        }
    }
}
