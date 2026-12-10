package mcbridge.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.Collection;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import mcbridge.agent.mixin.MixinAnnotationCompatExtension;
import mcbridge.agent.mixin.ModWeftMixinService;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigSource;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;

/**
 * 真实 SpongePowered Mixin 的接入点。
 *
 * 旧的 {@code ModLoader.registerRealMixins()} 只实现了 @Inject/@Redirect 等一个子集；
 * 这里把真正的 Mixin 0.8.7 作为第二级 ClassFileTransformer 接到 JVM 上：
 *   premain  -> prepare() 初始化 MixinService / MixinTransformer
 *   scan     -> ModLoader.registerMixinConfig() 逐个 Mixins.addConfiguration()
 *   transform-> MixinTransformer.transformClassBytes() 先于 ModWeft 自己的补丁执行
 *
 * 保留 {@code -Dmcbridge.mixin=legacy} 可以退回原来的子集，方便做 A/B 对照。
 */
public final class MixinBridge {

    private static final boolean REQUESTED =
            !"legacy".equalsIgnoreCase(System.getProperty("mcbridge.mixin", "real"));
    private static volatile boolean available = REQUESTED;
    private static volatile boolean prepared;
    private static volatile IMixinTransformer transformer;
    private static final Set<String> ERRORS = ConcurrentHashMap.newKeySet();
    /** Mixin 应用过程中加载辅助类会递归回到 transformer；直接放行内层，避免 ReEntranceTransformerError。 */
    private static final ThreadLocal<Boolean> IN_TRANSFORM =
            ThreadLocal.withInitial(() -> Boolean.FALSE);
    /** Mixin 的 ReEntranceLock 是全局的；并发/异常后可能残留深度，串行化并复位。 */
    private static final Object MIXIN_LOCK = new Object();
    private static volatile boolean lockResetFailed;

    private static final IMixinConfigSource SOURCE = new IMixinConfigSource() {
        @Override
        public String getId() {
            return "modweft";
        }

        @Override
        public String getDescription() {
            return "ModWeft in-process Mixin service";
        }
    };

    private MixinBridge() {}

    public static boolean isReal() {
        return available;
    }

    public static void prepare() {
        if (!available || prepared) {
            return;
        }
        prepared = true;
        try {
            // 让 MixinService 直接实例化我们的服务，而不是去 ServiceLoader 里
            // 撞上 Fabric/Forge 的 MixinServiceKnot / ModLauncher。
            System.setProperty("mixin.service", ModWeftMixinService.class.getName());
            System.setProperty("mixin.env.side", "CLIENT");

            // MixinExtras 必须在 MixinBootstrap.init() 之后初始化：它要往已经
            // 创建的 MixinEnvironment 里注册自己的注入点，顺序反了会报
            // "Environment conflict, mismatched versions or you didn't call MixinBootstrap.init()"。
            MixinBootstrap.init();
            MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.CLIENT);
            ModWeftMixinService service = (ModWeftMixinService) MixinService.getService();
            transformer = service.createTransformer();
            MixinEnvironment.getDefaultEnvironment().setActiveTransformer(transformer);

            try {
                if (!"0".equals(System.getProperty("mcbridge.mixinextras"))) {
                    com.llamalad7.mixinextras.MixinExtrasBootstrap.init();
                    // Mixin 0.8.7 把 @Redirect.at()/@ModifyArg.at() 改成了数组，
                    // MixinExtras 0.5.4 的 factory wrapper 仍按单值读取。把单元素
                    // 数组折叠成单值，Mixin 自己会再包回 List，两边都兼容。
                    com.llamalad7.mixinextras.utils.MixinInternals.registerExtension(
                            new MixinAnnotationCompatExtension(), true);
                    System.out.println("[mixin] MixinExtras initialized");
                }
            } catch (Throwable t) {
                System.out.println("[mixin] MixinExtras unavailable: " + t);
                t.printStackTrace(System.out);
            }

            gotoPhase(MixinEnvironment.Phase.DEFAULT);
            System.out.println("[mixin] real SpongePowered Mixin active, version="
                    + MixinEnvironment.getDefaultEnvironment().getVersion()
                    + ", compatibility=" + MixinEnvironment.getCompatibilityLevel());
        } catch (Throwable t) {
            available = false;
            System.out.println("[mixin] real Mixin unavailable, falling back to legacy: " + t);
            t.printStackTrace(System.out);
        }
    }

    /**
     * MixinBootstrap.init() 把环境停在 INIT；ModWeft 在 Main 之前完成扫描，
     * 所以直接推进到 DEFAULT，避免第一波 Minecraft 类在 INIT 阶段被跳过。
     */
    private static void gotoPhase(MixinEnvironment.Phase phase) throws Exception {
        Method m = MixinEnvironment.class.getDeclaredMethod("gotoPhase", MixinEnvironment.Phase.class);
        m.setAccessible(true);
        m.invoke(null, phase);
    }

    public static void addConfiguration(String configName) {
        if (!available || configName == null || configName.isBlank()) {
            return;
        }
        try {
            Mixins.addConfiguration(configName, SOURCE);
            System.out.println("[mixin] config registered: " + configName);
        } catch (Throwable t) {
            System.out.println("[mixin] config failed: " + configName + " -> " + t);
            Throwable c = t;
            for (int i = 0; i < 6 && c.getCause() != null && c.getCause() != c; i++) {
                c = c.getCause();
                System.out.println("[mixin]   caused by: " + c);
            }
            t.printStackTrace(System.out);
        }
    }

    /** 记录已经 define 过的 Mixin 合成类，避免重复定义。 */
    private static final Set<String> SYNTHETIC_DEFINED = ConcurrentHashMap.newKeySet();
    /** 目标类 -> 它引用到的 $Anonymous$ 合成类；等目标类构造器跑起来再定义。 */
    private static final java.util.Map<String, Set<String>> PENDING_ANONYMOUS =
            new ConcurrentHashMap<>();

    private static void noteAnonymousSynthetics(String targetInternal, byte[] classBytes) {
        try {
            String text = new String(classBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(net/minecraft/[A-Za-z0-9_/$]+\\$Anonymous\\$[A-Za-z0-9_]+)")
                    .matcher(text);
            while (matcher.find()) {
                String name = matcher.group(1);
                PENDING_ANONYMOUS.computeIfAbsent(targetInternal,
                        k -> ConcurrentHashMap.newKeySet()).add(name);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Define referenced $Anonymous$ classes immediately into the same loader.
     * Fabric's KnotClassLoader does this in loadClass(); the host uses the
     * platform AppClassLoader, which has no such hook.  Unsafe.defineClass is
     * the only way to inject a class into the already-existing loader without
     * an anchor class in that package.
     */
    private static void defineAnonymousSynthetics(byte[] classBytes, ClassLoader loader) {
        if (classBytes == null || loader == null || transformer == null) return;
        java.util.Set<String> names = new java.util.HashSet<>();
        try {
            String text = new String(classBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(net/minecraft/[A-Za-z0-9_/$]+\\$Anonymous\\$[A-Za-z0-9_]+)")
                    .matcher(text);
            while (matcher.find()) names.add(matcher.group(1));
        } catch (Throwable ignored) {
            return;
        }
        for (String internal : names) {
            if (!SYNTHETIC_DEFINED.add(internal)) continue;
            try {
                String dotted = internal.replace('/', '.');
                byte[] generated = transformer.generateClass(
                        MixinEnvironment.getCurrentEnvironment(), dotted);
                if (generated == null) {
                    SYNTHETIC_DEFINED.remove(internal);
                    System.out.println("[mixin] anonymous synthetic not generated: " + dotted);
                    continue;
                }
                Class<?> defined = defineWithUnsafe(dotted, generated, loader);
                System.out.println("[mixin] anonymous synthetic defined: " + defined.getName()
                        + " (" + generated.length + " bytes)");
            } catch (Throwable t) {
                // 定义失败不能把它记成已完成：Options 构造器尾部还会再试一次
                // MethodHandles.privateLookupIn 路径。
                SYNTHETIC_DEFINED.remove(internal);
                System.out.println("[mixin] anonymous synthetic define failed: " + internal + " -> " + t);
            }
        }
    }

    private static Class<?> defineWithUnsafe(String dotted, byte[] bytes, ClassLoader loader) throws Throwable {
        Class<?> unsafeType = Class.forName("jdk.internal.misc.Unsafe");
        java.lang.reflect.Field field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        java.lang.reflect.Method method = unsafeType.getMethod("defineClass",
                String.class, byte[].class, int.class, int.class, ClassLoader.class,
                java.security.ProtectionDomain.class);
        method.setAccessible(true);
        return (Class<?>) method.invoke(unsafe, dotted, bytes, 0, bytes.length, loader, null);
    }

    /**
     * 在目标类已经定义的时刻，把它的 $Anonymous$ 合成类定义到同一个类加载器。
     * OptionsIrisEarlyMixin 在 Options 构造器 TAIL 调用它；此时 Options.class
     * 已经可用，MethodHandles.privateLookupIn 能把合成类放进 net.minecraft.client。
     */
    public static void definePendingAnonymous(Class<?> anchor) {
        if (anchor == null || transformer == null) {
            return;
        }
        String internal = anchor.getName().replace('.', '/');
        Set<String> names = PENDING_ANONYMOUS.remove(internal);
        if (names == null || names.isEmpty()) {
            return;
        }
        for (String name : names) {
            if (!SYNTHETIC_DEFINED.add(name)) {
                System.out.println("[mixin] anonymous synthetic already defined: " + name);
                continue;
            }
            try {
                byte[] generated = transformer.generateClass(
                        MixinEnvironment.getCurrentEnvironment(), name.replace('/', '.'));
                if (generated == null) {
                    SYNTHETIC_DEFINED.remove(name);
                    System.out.println("[mixin] anonymous synthetic missing: " + name);
                    continue;
                }
                java.lang.invoke.MethodHandles.Lookup lookup =
                        java.lang.invoke.MethodHandles.privateLookupIn(
                                anchor, java.lang.invoke.MethodHandles.lookup());
                Class<?> defined = lookup.defineClass(generated);
                System.out.println("[mixin] anonymous synthetic defined: "
                        + defined.getName() + " (" + generated.length + " bytes)");
            } catch (Throwable t) {
                SYNTHETIC_DEFINED.remove(name);
                System.out.println("[mixin] anonymous synthetic define failed: " + name + " -> " + t);
                t.printStackTrace(System.out);
            }
        }
    }

    /**
     * Mixin 的 @ModifyArgs / lambda 注入会生成
     * org.spongepowered.asm.synthetic.* 合成类。JVM 不会为“找不到字节码”的类
     * 调用 ClassFileTransformer，所以这里在目标类转换完成后，扫描它引用的
     * 合成类，主动向 Mixin 要字节并用同包锚点定义到 app loader。
     */
    private static void defineSyntheticClasses(byte[] classBytes) {
        Set<String> names = new java.util.HashSet<>();
        try {
            String text = new String(classBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("org/spongepowered/asm/synthetic/[A-Za-z0-9_$/]+")
                    .matcher(text);
            while (matcher.find()) {
                names.add(matcher.group());
            }
        } catch (Throwable ignored) {
            return;
        }
        for (String internal : names) {
            if (!SYNTHETIC_DEFINED.add(internal)) {
                continue;
            }
            try {
                String dotted = internal.replace('/', '.');
                byte[] generated = transformer.generateClass(MixinEnvironment.getCurrentEnvironment(), dotted);
                if (generated != null) {
                    Class<?> defined = org.spongepowered.asm.synthetic.args.SyntheticAnchor.define(dotted, generated);
                    System.out.println("[mixin] synthetic class defined: " + defined.getName()
                            + " (" + generated.length + " bytes)");
                }
            } catch (Throwable t) {
                System.out.println("[mixin] synthetic class failed: " + internal + " -> " + t);
            }
        }
    }

    /**
     * Mixin 还会在目标包内生成 {@code Target$1EnumType$<hash>} 这类合成类
     * （典型：CreativeModeTabs 的 switch map）。它们不在原版 jar 里，JVM
     * 不会调用 transformer，必须扫描转换后的目标字节并主动定义。
     */
    private static void defineMixinInnerSynthetics(byte[] classBytes, ClassLoader loader) {
        if (classBytes == null || loader == null || transformer == null) return;
        Set<String> names = new java.util.HashSet<>();
        try {
            String text = new String(classBytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("(net/minecraft/[A-Za-z0-9_/$]+\\$[A-Za-z0-9_]+\\$[0-9a-f]{16,})")
                    .matcher(text);
            while (matcher.find()) names.add(matcher.group(1));
        } catch (Throwable ignored) {
            return;
        }
        for (String internal : names) {
            if (!SYNTHETIC_DEFINED.add(internal)) continue;
            try {
                String dotted = internal.replace('/', '.');
                byte[] generated = transformer.generateClass(
                        MixinEnvironment.getCurrentEnvironment(), dotted);
                if (generated == null) {
                    SYNTHETIC_DEFINED.remove(internal);
                    System.out.println("[mixin] inner synthetic not generated: " + dotted);
                    continue;
                }
                Class<?> defined;
                int slash = internal.lastIndexOf('/');
                String pkg = slash > 0 ? internal.substring(0, slash).replace('/', '.') : "";
                Class<?> anchor = Agent.findLoadedClassInPackage(pkg);
                if (anchor == null) {
                    // getAllLoadedClasses 在极早的 transform 里可能还看不到
                    // 同包类；CreativeModeTab 是 CreativeModeTabs 的稳定同包锚点。
                    try {
                        anchor = Class.forName(pkg + ".CreativeModeTab", false,
                                loader);
                    } catch (Throwable ignored) {
                    }
                }
                if (anchor != null) {
                    defined = java.lang.invoke.MethodHandles.privateLookupIn(
                            anchor, java.lang.invoke.MethodHandles.lookup())
                            .defineClass(generated);
                } else {
                    defined = defineWithUnsafe(dotted, generated, loader);
                }
                System.out.println("[mixin] inner synthetic defined: " + defined.getName()
                        + " (" + generated.length + " bytes)");
            } catch (Throwable t) {
                SYNTHETIC_DEFINED.remove(internal);
                System.out.println("[mixin] inner synthetic define failed: " + internal + " -> " + t);
            }
        }
    }

    /**
     * Mixin 0.8.7 的 ReEntranceLock 是进程级的，且异常路径可能不 pop。
     * 在串行化入口前复位深度和 semaphore，避免一次失败把后续所有类都带崩。
     */
    private static void resetReEntranceLock() {
        if (lockResetFailed) {
            return;
        }
        try {
            java.lang.reflect.Field processorField =
                    transformer.getClass().getDeclaredField("processor");
            processorField.setAccessible(true);
            Object processor = processorField.get(transformer);
            java.lang.reflect.Field lockField =
                    processor.getClass().getDeclaredField("lock");
            lockField.setAccessible(true);
            Object lock = lockField.get(processor);
            java.lang.reflect.Field depthField = lock.getClass().getDeclaredField("depth");
            depthField.setAccessible(true);
            depthField.setInt(lock, 0);
            java.lang.reflect.Field semaphoreField =
                    lock.getClass().getDeclaredField("semaphore");
            semaphoreField.setAccessible(true);
            semaphoreField.setBoolean(lock, false);
        } catch (Throwable t) {
            lockResetFailed = true;
            System.out.println("[mixin] reentrance lock reset unavailable: " + t);
        }
    }

    public static byte[] transform(ClassLoader loader, String internalName, byte[] bytes) {
        if (!available || transformer == null) {
            return bytes;
        }
        if (internalName == null) {
            return bytes;
        }
        // Mixin 的 lambda 注入会在目标包下生成
        // net.minecraft.client.Options$Anonymous$<hash> 这类合成类。
        // JVM 找不到它时仍会回调 transformer（此时 bytes 可能为 null），
        // 直接向 Mixin 要字节并返回，不能等 defineSyntheticClasses 的事后扫描。
        if (internalName.contains("$Anonymous$")) {
            try {
                String dottedSynthetic = internalName.replace('/', '.');
                byte[] generated = transformer.generateClass(
                        MixinEnvironment.getCurrentEnvironment(), dottedSynthetic);
                if (generated != null) {
                    System.out.println("[mixin] generated anonymous synthetic: "
                            + dottedSynthetic + " (" + generated.length + " bytes)");
                    return generated;
                }
            } catch (Throwable t) {
                System.out.println("[mixin] anonymous synthetic failed: " + internalName + " -> " + t);
            }
        }
        if (bytes == null) {
            return bytes;
        }
        if (internalName.startsWith("mcbridge/")
                || internalName.startsWith("org/spongepowered/")
                || internalName.startsWith("com/llamalad7/")
                || internalName.startsWith("org/objectweb/asm/")
                || internalName.startsWith("java/")
                || internalName.startsWith("javax/")
                || internalName.startsWith("jdk/")
                || internalName.startsWith("sun/")
                || internalName.startsWith("com/sun/")
                || internalName.startsWith("org/apache/logging/")
                || internalName.startsWith("org/slf4j/")) {
            return bytes;
        }
        String dotted = internalName.replace('/', '.');
        if (ModLoader.isMixinClass(dotted) && !ModLoader.isAccessorMixin(dotted)) {
            return bytes;
        }
        if (IN_TRANSFORM.get()) {
            return bytes;
        }
        IN_TRANSFORM.set(Boolean.TRUE);
        try {
            ModWeftMixinService.pushContextLoader(loader);
            byte[] out;
            synchronized (MIXIN_LOCK) {
                resetReEntranceLock();
                out = transformer.transformClassBytes(dotted, dotted, bytes);
            }
            if (out != null && out != bytes) {
                defineSyntheticClasses(out);
                defineAnonymousSynthetics(out, loader);
                defineMixinInnerSynthetics(out, loader);
                noteAnonymousSynthetics(internalName, out);
                String dumpDir = System.getProperty("mcbridge.dumpDir");
                if (dumpDir != null) {
                    try {
                        java.nio.file.Path dir = java.nio.file.Path.of(dumpDir, "mixin");
                        java.nio.file.Files.createDirectories(dir);
                        java.nio.file.Files.write(dir.resolve(dotted + ".class"), out);
                    } catch (Throwable ignored) {
                    }
                }
                return out;
            }
            return bytes;
        } catch (Throwable t) {
            if (ERRORS.add(dotted)) {
                System.out.println("[mixin] transform failed: " + dotted + " -> " + t);
                Throwable cause = t.getCause();
                if (cause != null) {
                    System.out.println("[mixin] cause: " + cause);
                }
                t.printStackTrace(System.out);
            }
            return bytes;
        } finally {
            ModWeftMixinService.popContextLoader();
            IN_TRANSFORM.set(Boolean.FALSE);
        }
    }

    /** 第二级 transformer：必须先于 Agent.MainTransformer 注册。 */
    public static final class Transformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> beingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (className == null || !available) {
                return null;
            }
            byte[] out = MixinBridge.transform(loader, className, classfileBuffer);
            return out == classfileBuffer ? null : out;
        }
    }

    /** 给诊断用：真实 Mixin 当前是否接管。 */
    public static String status() {
        return available
                ? "real" + (transformer == null ? " (not created)" : "")
                : "legacy/fallback";
    }

    public static Collection<String> errors() {
        return Collections.unmodifiableSet(ERRORS);
    }
}
