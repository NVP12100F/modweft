package mcbridge.agent;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import mcbridge.bridgemap.ClassFile;

/**
 * 极简 Fabric 模组加载器。
 *
 * 只认 <code>fabric.mod.json</code> 里的 <code>entrypoints.main</code>，
 * 每个 entrypoint 写成 <code>a.b.C::method</code>。扫描在 premain 里做，
 * 真正调用推迟到游戏主类跑起来之后 —— 那时 MC 的类才加载得动。
 */
public final class ModLoader {

    /** modid -> 启动时要做的事。 */
    private static final Map<String, List<Runnable>> ENTRIES = new LinkedHashMap<>();
    /** modid -> client 阶段才执行的事（main 和 client 入口并存时，client 不能提前跑）。 */
    private static final Map<String, List<Runnable>> CLIENT_ENTRIES = new LinkedHashMap<>();
    /** modid -> 它自己的类加载器，mixin handler 要靠它找类。 */
    private static final Map<String, URLClassLoader> LOADERS = new LinkedHashMap<>();
    /** modid -> 非 main/client 入口（modmenu、sodium:config_api_user 等）。 */
    private static final Map<String, Map<String, List<String>>> EXTRA_ENTRYPOINTS =
            new LinkedHashMap<>();
    /** 目前只需要把设置界面插件的入口暴露给 FabricLoader；main/client 仍走 ENTRIES。 */
    private static final List<String> EXTRA_ENTRYPOINT_KEYS =
            List.of("modmenu", "sodium:config_api_user");
    /** 目标类的内部名 -> 要注入的 {method, desc, marker}。 */
    private static final Map<String, List<String[]>> SPECS = new LinkedHashMap<>();
    /** marker -> 被注入的指令真正要执行的动作。 */
    private static final Map<String, Runnable> HOOKS = new LinkedHashMap<>();
    /** 同一 mixin handler 的 cancel 日志只打一次，避免字体渲染每帧刷爆日志。 */
    private static final java.util.Set<String> CANCEL_LOGGED = new java.util.HashSet<>();
    /** marker -> 需要"目标对象"的钩子。注入点带 aload_0 时走这张表。 */
    private static final Map<String, java.util.function.Consumer<Object>> TARGET_HOOKS =
            new LinkedHashMap<>();
    /** 目标类 -> @Redirect 的调用点改写描述（每个元素见 registerOneRedirect）。 */
    private static final Map<String, List<String[]>> REDIRECTS = new LinkedHashMap<>();
    /** 目标类 -> @Redirect(FIELD) 的 getfield 改写描述。 */
    private static final Map<String, List<String[]>> FIELDREDIRECTS = new LinkedHashMap<>();
    /** marker -> @Redirect 的处理动作；receiver 由改写后的调用点送进来。 */
    private static final Map<String, RedirectHook> REDIRECT_HOOKS = new LinkedHashMap<>();
    /** 同一个 mixin 类的多个 @Inject/@Redirect 处理方法共享一个实例：
     *  @Unique 字段（例如 Sodium 的 renderer）才能像真 Mixin 一样在钩子之间保留状态。 */
    private static final Map<String, Object> MIXIN_INSTANCES = new LinkedHashMap<>();
    /** mixin 类 -> 它的 loader，供目标类里的接口桥懒创建共享实例。 */
    private static final Map<String, URLClassLoader> MIXIN_LOADERS = new LinkedHashMap<>();
    /** 目标类 -> 要补的接口桥 {interface, mixinClass, methodName, descriptor}。 */
    private static final Map<String, List<String[]>> INTERFACE_BRIDGES = new LinkedHashMap<>();
    /** 目标类 -> 只加接口、不加桥方法（@Accessor 接口的方法本身已有默认实现）。 */
    private static final Map<String, java.util.Set<String>> EXTRA_INTERFACES = new LinkedHashMap<>();
    /** 目标类内部名 -> Access Widener 规则 {kind, targetType, name, desc}。 */
    private static final Map<String, List<String[]>> AW_RULES = new LinkedHashMap<>();
    private static final java.util.Set<String> REGISTERED_AW = new java.util.HashSet<>();
    /** 是否已经注册过任何 Access Widener 规则（只有真正带了 AW 的 Mod 才需要放宽宿主）。 */
    public static boolean hasAccessWidenerRules() {
        return !AW_RULES.isEmpty();
    }

    /** Access Widener 解析出的规则数量。 */
    public static int accessWidenerRuleCount() {
        int n = 0;
        for (List<String[]> v : AW_RULES.values()) {
            n += v.size();
        }
        return n;
    }

    private static final Map<String, java.util.Set<String>> EXTRA_SIGS = new LinkedHashMap<>();
    /** appendToSystemClassLoaderSearch 之后必须把 JarFile 留住，否则 JVM 可能提前关掉。 */
    private static final List<JarFile> SYSTEM_JARS = new ArrayList<>();

    /** 真实 Mixin 的配置名 -> 拥有该配置的 mod 类加载器。 */
    private static final Map<String, URLClassLoader> MIXIN_CONFIG_LOADERS = new LinkedHashMap<>();
    /** 真实 Mixin 处理类名（点号） -> 拥有该类的 mod 类加载器。 */
    private static final Map<String, URLClassLoader> MIXIN_CLASS_LOADERS = new LinkedHashMap<>();
    private static final Map<String, Path> MIXIN_CONFIG_JARS = new LinkedHashMap<>();

    /**
     * 当前平台。auto 保持 Fabric 优先的老行为；forge / neoforge 时，
     * 同时带 fabric.mod.json 和 Forge 清单的多加载器 jar 会走 Forge 入口。
     * 由 -Dmcbridge.platform=forge|neoforge 指定。
     */
    private static final String PLATFORM = System.getProperty("mcbridge.platform", "auto");

    /** 把模组 jar 也挂到 system classloader 搜索路径，让 app loader 里的目标类能解析
     *  模组接口（Sodium 的 LevelRenderer 必须实现 LevelRendererExtension，否则
     *  LevelExtractorMixin 的 checkcast 会 ClassCastException）。 */
    /** transformer 用：这个类名有没有预改写过的 mixin 字节。 */
    public static byte[] mixinPatch(String dottedName) {
        return MIXIN_PATCHES.get(dottedName);
    }

    /** 是否有某个 mod 的 mixin（用来决定是否启用 Sodium 的渲染替身）。 */
    public static boolean hasMixinFrom(String token) {
        for (String name : MIXIN_PATCHES.keySet()) {
            if (name.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把一份真实 Mixin 配置交给 ModWeftMixinService：
     * 记下配置属于哪个 mod 的类加载器，并预扫描 package / mixins / plugin，
     * 让 Mixin 的 IClassProvider 能在正确的 URLClassLoader 里找处理类。
     */
    public static void registerMixinConfig(String id, String cfg, URLClassLoader loader, Path jar) {
        if (cfg == null || cfg.isBlank()) {
            return;
        }
        if (MIXIN_CONFIG_LOADERS.containsKey(cfg)) {
            System.out.println("[mixin] duplicate config " + cfg + " from " + id + ", keeping first");
            return;
        }
        MIXIN_CONFIG_LOADERS.put(cfg, loader);
        MIXIN_CONFIG_JARS.put(cfg, jar);
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry ce = zf.getEntry(cfg);
            if (ce == null) {
                PROBLEMS.add(id + ": mixin config missing " + cfg);
                System.out.println("[mixin] " + id + ": config missing " + cfg);
                return;
            }
            String text = new String(zf.getInputStream(ce).readAllBytes(), StandardCharsets.UTF_8);
            String pkg = scalar(text, "package");
            if (pkg == null || pkg.isBlank()) {
                PROBLEMS.add(id + ": " + cfg + " has no package");
                System.out.println("[mixin] " + id + ": " + cfg + " has no package");
                return;
            }
            List<String> classes = new ArrayList<>();
            classes.addAll(jsonStringArray(text, "mixins"));
            classes.addAll(jsonStringArray(text, "client"));
            classes.addAll(jsonStringArray(text, "server"));
            for (String simple : classes) {
                if (simple != null && !simple.isBlank()) {
                    MIXIN_CLASS_LOADERS.put(pkg + "." + simple, loader);
                }
            }
            String plugin = scalar(text, "plugin");
            if (plugin != null && !plugin.isBlank()) {
                MIXIN_CLASS_LOADERS.put(plugin.indexOf('.') >= 0 ? plugin : pkg + "." + plugin, loader);
            }
            System.out.println("[mixin] " + id + " -> " + cfg + " (" + classes.size()
                    + " class(es), package " + pkg + ")");
        } catch (Throwable t) {
            PROBLEMS.add(id + ": mixin config " + cfg + " -> " + t);
            System.out.println("[mixin] " + id + ": cannot read " + cfg + ": " + t);
            return;
        }
        MixinBridge.addConfiguration(cfg);
    }

    /** MixinService 读配置/refmap 时用：先在配置所属 jar 找，再扫所有 mod jar。 */
    public static InputStream openMixinResource(String name) {
        URLClassLoader owner = MIXIN_CONFIG_LOADERS.get(name);
        if (owner != null) {
            InputStream in = owner.getResourceAsStream(name);
            if (in != null) {
                return sanitizeMixinResource(name, in);
            }
        }
        for (URLClassLoader loader : MIXIN_CONFIG_LOADERS.values()) {
            InputStream in = loader.getResourceAsStream(name);
            if (in != null) {
                return sanitizeMixinResource(name, in);
            }
        }
        for (URLClassLoader loader : LOADERS.values()) {
            InputStream in = loader.getResourceAsStream(name);
            if (in != null) {
                return sanitizeMixinResource(name, in);
            }
        }
        return null;
    }

    /**
     * Iris 1.12.3 的 {@code MixinOptions_Entrypoint} 在 Minecraft 构造器里
     * 对 {@code new Options(...)} 做 INVOKE 注入；Mixin 0.8.7 会生成损坏的
     * 常量池索引（VerifyError: Illegal type at constant pool entry 4887）。
     * 只从配置的 client 列表里摘掉这一个 mixin，Iris 的其余配置照常应用；
     * Iris 的早期初始化由 ModWeft 的 OptionsIrisEarlyMixin 在 Options 构造
     * 结束时补上。改动只发生在内存里的配置流，不改用户 jar。
     */
    private static InputStream sanitizeMixinResource(String name, InputStream in) {
        if (!"mixins.iris.json".equals(name)) {
            return in;
        }
        try {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            in.close();
            String patched = text
                    .replace("\"MixinOptions_Entrypoint\",", "")
                    .replace(",\"MixinOptions_Entrypoint\"", "")
                    .replace("\"MixinOptions_Entrypoint\"", "");
            if (!patched.equals(text)) {
                System.out.println("[mixin] iris: skipped MixinOptions_Entrypoint "
                        + "(Mixin 0.8.7 ctor-INVOKE VerifyError)");
            }
            return new java.io.ByteArrayInputStream(patched.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            System.out.println("[mixin] iris config sanitize failed: " + t);
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    /** Mixin 处理类属于哪个 mod 的类加载器；找不到返回 null。 */
    public static URLClassLoader mixinClassLoader(String dottedName) {
        return MIXIN_CLASS_LOADERS.get(dottedName);
    }

    public static boolean isMixinClass(String dottedName) {
        return MIXIN_CLASS_LOADERS.containsKey(dottedName);
    }

    /**
     * 静态 @Accessor/@Invoker 的处理类必须允许 Mixin 自己改写接口方法体。
     * Mixin 0.8.7 的 MixinCoprocessorAccessor 会在访问器接口被加载时，把
     * 抛 AssertionError 的桩方法替换成读取目标字段/调用目标方法的代理。
     * 如果这里像普通 @Mixin 处理类一样跳过，访问器接口会保持桩实现。
     */
    public static boolean isAccessorMixin(String dottedName) {
        if (dottedName == null) {
            return false;
        }
        String simple = dottedName.substring(dottedName.lastIndexOf('.') + 1);
        return simple.endsWith("Accessor") || simple.endsWith("Invoker");
    }

    /** 读某个 mixin 处理类的原始字节，供 MixinService 的 IClassBytecodeProvider 使用。 */
    public static byte[] mixinClassBytes(String dottedName) {
        String path = dottedName.replace('.', '/') + ".class";
        URLClassLoader owner = MIXIN_CLASS_LOADERS.get(dottedName);
        if (owner != null) {
            try (InputStream in = owner.getResourceAsStream(path)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (IOException ignored) {
            }
        }
        for (URLClassLoader loader : LOADERS.values()) {
            try (InputStream in = loader.getResourceAsStream(path)) {
                if (in != null) {
                    return in.readAllBytes();
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    public static List<URLClassLoader> mixinLoaders() {
        return new ArrayList<>(new java.util.LinkedHashSet<>(MIXIN_CLASS_LOADERS.values()));
    }

    public static List<URL> mixinClassPath() {
        List<URL> out = new ArrayList<>();
        for (URLClassLoader loader : mixinLoaders()) {
            out.addAll(java.util.Arrays.asList(loader.getURLs()));
        }
        return out;
    }

    /**
     * 目标类已挂的 @Accessor 接口里，是否有一个和 newIface 同签名的 default 方法。
     * 典型冲突：Lithium 三个 ServerLevelAccessor 都把 getEntityManager 改写成
     * default，全部挂到 ServerLevel 后 JVM 报 "Conflicting default methods"。
     * 只保留第一个接口，避免目标类变成不可用的冲突状态。
     */
    private static boolean hasDefaultConflict(String target, String newIface,
                                              URLClassLoader loader) {
        java.util.Set<String> existing = EXTRA_INTERFACES.get(target);
        if (existing == null || existing.isEmpty()) {
            return false;
        }
        java.util.Set<String> sigs = new java.util.LinkedHashSet<>();
        try {
            // 这里必须用 prepareAccessorMethods 之后的字节：原 mixin 接口里的
            // getEntityManager 还是 abstract，改写后才变成 default。
            byte[] prepared = mixinPatch(newIface);
            if (prepared == null) {
                prepared = ClassFile.parse(loader.getResourceAsStream(
                        newIface.replace('.', '/') + ".class").readAllBytes()).toBytes();
            }
            for (String[] m : ClassFile.parse(prepared).methods()) {
                int flags = Integer.parseInt(m[2]);
                if ((flags & 0x0001) != 0 && (flags & 0x0400) == 0) {
                    sigs.add(m[0] + m[1]);            // public 非 abstract = default
                }
            }
        } catch (Throwable t) {
            return false;
        }
        if (sigs.isEmpty()) {
            return false;
        }
        for (String old : existing) {
            try (InputStream in = loader.getResourceAsStream(old.replace('.', '/') + ".class")) {
                if (in == null) {
                    continue;
                }
                for (String[] m : ClassFile.parse(in.readAllBytes()).methods()) {
                    int flags = Integer.parseInt(m[2]);
                    if ((flags & 0x0001) != 0 && (flags & 0x0400) == 0
                            && sigs.contains(m[0] + m[1])) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // 读不到旧接口就按不冲突处理，避免把正常接口误删。
            }
        }
        return false;
    }

    /** transformer 用：目标类需要额外实现的 @Accessor 接口。 */    public static java.util.List<String> extraInterfaces(String targetClass) {
        java.util.Set<String> set = EXTRA_INTERFACES.get(targetClass);
        if (set == null) {
            set = EXTRA_INTERFACES.get(targetClass.replace('/', '.'));
        }
        if (set == null) {
            set = EXTRA_INTERFACES.get(targetClass.replace('.', '/'));
        }
        return set == null ? java.util.Collections.emptyList() : new java.util.ArrayList<>(set);
    }

    public static void appendToSystem(Instrumentation inst, Path modsDir) {
        if (inst == null || modsDir == null || !Files.isDirectory(modsDir)) {
            return;
        }
        Path nestedDir = modsDir.getParent() == null ? null
                : modsDir.getParent().resolve("mcbridge").resolve("nested");
        try (Stream<Path> s = Files.list(modsDir)) {
            for (Path p : (Iterable<Path>) s
                    .filter(x -> x.getFileName().toString().toLowerCase().endsWith(".jar"))::iterator) {
                // In meta mode Fabric Loader owns fabric-api and its nested
                // modules.  Putting the same classes on the system loader makes
                // entrypoints run against a second copy of the API statics
                // (e.g. "fabric:all already registered").
                if (Boolean.getBoolean("mcbridge.meta")
                        && p.getFileName().toString().toLowerCase().startsWith("fabric-api")) {
                    System.out.println("[loader] meta: fabric-api stays on Fabric loader, skip system append");
                    appendFabricMixinClassesToSystem(inst, p, nestedDir);
                    continue;
                }
                appendJarToSystem(inst, p.toFile());
                appendNestedJarsToSystem(inst, p, nestedDir);
            }
        } catch (IOException e) {
            System.out.println("[loader] cannot append system jars: " + e);
        }
    }

    /**
     * Fabric API's accessor mixins add interfaces (e.g. MinecraftAccessor) to
     * vanilla classes.  Minecraft itself is loaded by the system loader, so
     * those interface classes must be visible there too; the API/impl classes
     * stay on Fabric's own mod loaders to avoid duplicate static state.
     */
    private static void appendFabricMixinClassesToSystem(Instrumentation inst, Path outer, Path nestedDir) {
        if (nestedDir == null) return;
        try {
            Files.createDirectories(nestedDir);
            Path bridge = nestedDir.resolve("fabric-mixins-bridge.jar");
            java.util.Set<String> seen = new java.util.HashSet<>();
            try (java.util.zip.ZipOutputStream zout = new java.util.zip.ZipOutputStream(
                    Files.newOutputStream(bridge, java.nio.file.StandardOpenOption.CREATE,
                            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING));
                 JarFile jf = new JarFile(outer.toFile())) {
                java.util.Enumeration<java.util.jar.JarEntry> entries = jf.entries();
                while (entries.hasMoreElements()) {
                    java.util.jar.JarEntry entry = entries.nextElement();
                    if (!entry.getName().toLowerCase().endsWith(".jar")) continue;
                    try (java.util.zip.ZipInputStream zin = new java.util.zip.ZipInputStream(
                            jf.getInputStream(entry))) {
                        java.util.zip.ZipEntry e;
                        while ((e = zin.getNextEntry()) != null) {
                            String name = e.getName();
                            if (e.isDirectory() || !name.endsWith(".class")
                                    || !name.startsWith("net/fabricmc/fabric/")
                                    || !seen.add(name)) {
                                continue;
                            }
                            // Fabric API's mixins add interfaces to vanilla
                            // classes loaded by the system loader; those
                            // interfaces and the classes their default methods
                            // reference must all resolve there.  Entrypoints
                            // still run from Fabric's own mod loaders.
                            byte[] data = zin.readAllBytes();
                            // Vanilla classes loaded by the system loader must
                            // be able to access these mixin interfaces, even
                            // when the original interface is package-private.
                            data = ClassFile.makeClassPublic(data);
                            zout.putNextEntry(new java.util.zip.ZipEntry(name));
                            zout.write(data);
                            zout.closeEntry();
                        }
                    }
                }
            }
            System.out.println("[loader] meta: fabric mixin classes on system = " + seen.size());
            appendJarToSystem(inst, bridge.toFile());
        } catch (Throwable t) {
            System.out.println("[loader] cannot build fabric mixin bridge: " + t);
        }
    }

    private static void appendJarToSystem(Instrumentation inst, java.io.File file) {
        try {
            JarFile jf = new JarFile(file);
            inst.appendToSystemClassLoaderSearch(jf);
            SYSTEM_JARS.add(jf);
            System.out.println("[loader] system classpath += " + file.getName());
        } catch (Throwable t) {
            System.out.println("[loader] cannot append " + file.getName() + ": " + t);
        }
    }

    /** Sodium 这类 jar 把 Fabric API 放在 META-INF/jars；system classpath 必须也看到它们。 */
    private static void appendNestedJarsToSystem(Instrumentation inst, Path outer, Path nestedDir) {
        if (nestedDir == null) {
            return;
        }
        try (JarFile jf = new JarFile(outer.toFile())) {
            java.util.Enumeration<java.util.jar.JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                java.util.jar.JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.toLowerCase().endsWith(".jar") || entry.isDirectory()) {
                    continue;
                }
                Files.createDirectories(nestedDir);
                Path out = nestedDir.resolve(name.replace('/', '_'));
                if (!Files.exists(out)) {
                    try (java.io.InputStream in = jf.getInputStream(entry)) {
                        Files.copy(in, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                appendJarToSystem(inst, out.toFile());
            }
        } catch (Throwable t) {
            System.out.println("[loader] cannot append nested jars of " + outer.getFileName() + ": " + t);
        }
    }

    /** 目标类 -> @ModifyArg 的调用点描述 {method, desc, marker, owner, name, targetDesc, index}。 */
    private static final Map<String, List<String[]>> MODIFYARGS = new LinkedHashMap<>();
    /** marker -> @ModifyArg 的处理动作。 */
    private static final Map<String, RedirectHook> MODIFYARG_HOOKS = new LinkedHashMap<>();
    /** @Shadow 方法被改写后的类字节；MixinAwareLoader 按类名查这里。 */
    private static final Map<String, byte[]> MIXIN_PATCHES =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** modid -> 它声明的版本；FabricLoader.getModContainer 会回来取。 */
    private static final Map<String, String> VERSIONS = new LinkedHashMap<>();
    /** modid -> 元数据里写的显示名；ModList.getMods() 的 getDisplayName() 用它。 */
    private static final Map<String, String> DISPLAY_NAMES = new LinkedHashMap<>();
    /** modid -> 它声明的依赖（fabric.mod.json 的 depends / mods.toml 的 [[dependencies]]）。 */
    private static final Map<String, List<String>> DEPENDS = new LinkedHashMap<>();
    /** modid -> fabric / forge / neoforge；诊断报告按加载器分组用。 */
    private static final Map<String, String> PLATFORMS = new LinkedHashMap<>();
    /** NeoForge 模组 jar：@EventBusSubscriber 扫描和生命周期派发用。 */
    private static final Map<String, Path> NEO_JARS = new LinkedHashMap<>();
    /** modid -> jar 内带 @EventBusSubscriber 的类名；真正实例化延迟到 startAll。 */
    private static final Map<String, List<String>> NEO_SUBSCRIBERS = new LinkedHashMap<>();
    /** 类内部名 -> AT 规则；规则格式和 Fabric AW 共用 ClassFile.applyAccessWidener。 */
    private static final Map<String, List<String[]>> ACCESS_TRANSFORMERS = new LinkedHashMap<>();
    private static boolean neoCommonSetupFired;
    private static boolean neoClientSetupFired;
    private static boolean neoLoadCompleteFired;
    /** 这些不是"模组"，是平台自报的名字，依赖表里出现它们直接忽略，不算缺失。 */
    private static final List<String> PLATFORM_IDS = List.of(
            "fabricloader", "fabric", "minecraft", "java", "forge", "neoforge", "minecraftforge");
    private static final List<String> PROBLEMS = new ArrayList<>();
    /** 只有 client 入口的 mod：必须等 Minecraft 实例/窗口建好再跑，不能挤在注册窗口。 */
    private static final java.util.Set<String> CLIENT_ONLY = new java.util.LinkedHashSet<>();
    /** 同类 mixin/redirect 异常只打前几次；Sodium 每帧触发会刷爆日志。 */
    private static final Map<String, Integer> WARN_COUNTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static boolean started;
    private static boolean clientStarted;
    /** 扫过一次就记住，资源包桥还要回来取各个 jar 里的 assets。 */
    private static Path modsRoot;

    private ModLoader() {}

    /** 资源包桥取 mods 目录用。 */
    public static Path modsDir() {
        return modsRoot;
    }

    private static void registerSodiumViewAreaFix() {
        String target = "net/minecraft/client/renderer/LevelRenderer";
        String marker = "debug:fix-sodium-viewarea";
        SPECS.computeIfAbsent(target, k -> new ArrayList<>()).add(new String[]{
                "repositionCamera",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                marker, "HEAD", "1"
        });
        TARGET_HOOKS.put(marker, Hook::fixSodiumViewArea);
    }

    /**
     * Fabric API 是 bundle，真正的模块在 META-INF/jars/ 里。
     * ModMenu 用到的 screen/key-mapping/lifecycle/resource-loader，
     * Sodium 用到的 block-getter/rendering-fluids/resource-loader-v0，
     * 以及 ForgeConfigAPIPort 同步配置所需的 networking，都需要按独立模块登记：
     * 依赖 ID、入口点、access widener、mixin 配置。只把嵌套 jar 加进 classpath 是不够的。
     */
    private static final java.util.Set<String> NESTED_MODULE_WHITELIST = java.util.Set.of(
            "fabric-api-base",
            "fabric-screen-api-v1",
            "fabric-key-mapping-api-v1",
            "fabric-lifecycle-events-v1",
            "fabric-rendering-v1",
            "fabric-resource-loader-v1",
            "fabric-resource-loader-v0",
            "fabric-block-getter-api-v2",
            "fabric-rendering-fluids-v1",
            "fabric-command-api-v2",
            "fabric-creative-tab-api-v1",
            "fabric-networking-api-v1"
    );

    /** ModMenu 的图标解析以 gameDir 为根；把 unknown_icon.png 复制过去。 */
    private static void ensureModMenuIcon(Path modsDir) {
        try {
            Path iconDir = modsDir.getParent().resolve("mcbridge-icons");
            Path target = iconDir.resolve("unknown.png");
            if (Files.isRegularFile(target) && Files.size(target) > 0) {
                return;
            }
            Files.createDirectories(iconDir);
            for (Path jar : Files.list(modsDir).toArray(Path[]::new)) {
                String name = jar.getFileName().toString().toLowerCase();
                if (!name.contains("modmenu") || !name.endsWith(".jar")) {
                    continue;
                }
                try (ZipFile zf = new ZipFile(jar.toFile())) {
                    ZipEntry entry = zf.getEntry("assets/modmenu/unknown_icon.png");
                    if (entry != null) {
                        try (InputStream in = zf.getInputStream(entry)) {
                            Files.copy(in, target,
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                        System.out.println("[loader] ModMenu icon -> " + target);
                        return;
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[loader] ModMenu icon failed: " + t);
        }
    }

    /**
     * Fabric API 的嵌套模块 config 也必须一次性预登记完。
     * 只要有一个 config 触发第一次 transform，MixinProcessor 就会锁定
     * pendingConfigs；后面再登记的 key-mapping / networking 都不会生效。
     * networking 放在最后：它包含 server 侧目标，登记它本身可能触发 transform。
     */
    private static void preRegisterAccessWideners(List<Path> jars) {
        for (Path jar : jars) {
            String json = readJarText(jar, "fabric.mod.json");
            if (json != null) {
                registerAccessWidener(jar, json);
            }
        }
    }

    /**
     * TACZ 1.2.0 的 ScopeMaskRenderer 直接读 RenderPipelines.MATRICES_FOG_SNIPPET，
     * 但它自带的 tacz.accesswidener 没有这条规则；26.3 运行时该字段是 private。
     * 这里补一条宿主 AW，避免 ScopeMaskRenderer 静态初始化时 IllegalAccessError。
     */
    private static void registerKnownAccessWideners() {
        AW_RULES.computeIfAbsent("net/minecraft/client/renderer/RenderPipelines", k -> new ArrayList<>())
                .add(new String[]{"accessible", "field", "MATRICES_FOG_SNIPPET",
                        "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline$Snippet;"});
        AW_RULES.computeIfAbsent("net/minecraft/client/renderer/RenderPipelines", k -> new ArrayList<>())
                .add(new String[]{"accessible", "field", "ENTITY_SNIPPET",
                        "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline$Snippet;"});
        // TACZ 的 ScopeTextRenderTypes.<clinit> 直接读 WORLD_TEXT_SNIPPET；
        // tacz.accesswidener 同样没有这条规则，26.3 运行时为 private。
        AW_RULES.computeIfAbsent("net/minecraft/client/renderer/RenderPipelines", k -> new ArrayList<>())
                .add(new String[]{"accessible", "field", "WORLD_TEXT_SNIPPET",
                        "Lcom/mojang/renderpearl/api/pipeline/RenderPipeline$Snippet;"});
        AW_RULES.computeIfAbsent("net/minecraft/client/renderer/item/ItemModels", k -> new ArrayList<>())
                .add(new String[]{"accessible", "field", "ID_MAPPER",
                        "Lnet/minecraft/util/ExtraCodecs$LateBoundIdMapper;"});
    }

    private static void preloadServerNetworkingTargets() {
        String[] targets = {
                "net.minecraft.server.network.ServerCommonPacketListenerImpl",
                "net.minecraft.server.network.ServerGamePacketListenerImpl"
        };
        for (String target : targets) {
            try {
                Class<?> type = Class.forName(target, false, ModLoader.class.getClassLoader());
                System.out.println("[loader] preloaded " + target + " interfaces="
                        + java.util.Arrays.toString(type.getInterfaces()));
            } catch (Throwable t) {
                System.out.println("[loader] preload failed " + target + ": " + t);
            }
        }
    }

    private static void preRegisterWhitelistedNestedModules(List<Path> jars) {
        java.util.List<String> order = java.util.List.of(
                "fabric-api-base",
                "fabric-screen-api-v1",
                "fabric-key-mapping-api-v1",
                "fabric-lifecycle-events-v1",
                "fabric-creative-tab-api-v1",
                "fabric-command-api-v2",
                "fabric-networking-api-v1",
                "fabric-rendering-v1",
                "fabric-resource-loader-v1",
                "fabric-resource-loader-v0",
                "fabric-block-getter-api-v2",
                "fabric-rendering-fluids-v1"
        );
        Map<String, Object[]> found = new LinkedHashMap<>();
        for (Path jar : jars) {
            String name = jar.getFileName().toString().toLowerCase();
            if (!name.contains("fabric-api-0.")) {
                continue;
            }
            try {
                String outerJson = readJarText(jar, "fabric.mod.json");
                if (outerJson == null) {
                    continue;
                }
                for (URL nestedUrl : extractNestedJars(jar, outerJson)) {
                    Path nested = Path.of(nestedUrl.toURI());
                    String json = readJarText(nested, "fabric.mod.json");
                    if (json == null) {
                        continue;
                    }
                    String moduleId = scalar(json, "id");
                    if (moduleId == null
                            || !NESTED_MODULE_WHITELIST.contains(moduleId)
                            || LOADERS.containsKey(moduleId)
                            || found.containsKey(moduleId)) {
                        continue;
                    }
                    found.put(moduleId, new Object[]{nestedUrl, nested, json});
                }
            } catch (Throwable t) {
                System.out.println("[loader] pre-register nested modules failed: " + t);
            }
        }
        for (String id : order) {
            Object[] item = found.get(id);
            if (item == null || LOADERS.containsKey(id)) {
                continue;
            }
            URLClassLoader loader = new URLClassLoader(
                    new URL[]{(URL) item[0]}, ClassLoader.getSystemClassLoader());
            // networking 的 access widener 会提前加载 ClientPacketListener /
            // ServerGamePacketListenerImpl；先登记它的 mixin 配置，避免
            // MixinProcessor 在 AW 阶段就锁定 pendingConfigs。
            if ("fabric-networking-api-v1".equals(id)) {
                registerRealMixins(id, loader, (Path) item[1], (String) item[2]);
            }
            registerNestedFabricModule(id, loader, (Path) item[1], (String) item[2]);
        }
    }

    private static void registerNestedFabricModules(String ownerId, URLClassLoader loader,
                                                    List<URL> nestedUrls) {
        // ModMenu 自带的是旧版 Fabric API 模块；真正的版本由 fabric-api bundle
        // 提供。这里跳过 ModMenu 的嵌套 jars，避免先注册 2.0.6 再把 2.0.7 挡掉。
        if ("modmenu".equals(ownerId)) {
            return;
        }
        if (nestedUrls == null || nestedUrls.isEmpty()) {
            return;
        }
        // Screen 模块必须最先登记：一旦其他模块的 mixin 配置先加载了 Screen，
        // ScreenMixin 就再也没有机会把 ScreenExtensions 合进去。
        // fabric-api-base 是 screen 模块的依赖，放在它前面。
        java.util.List<URL> ordered = new java.util.ArrayList<>(nestedUrls);
        ordered.sort(java.util.Comparator.comparingInt(u -> {
            String s = u.toString();
            if (s.contains("fabric-api-base-")) {
                return 0;
            }
            if (s.contains("fabric-screen-api-v1-")) {
                return 1;
            }
            return 2;
        }));
        for (URL url : ordered) {
            Path nested;
            try {
                nested = Path.of(url.toURI());
            } catch (Exception e) {
                continue;
            }
            String json = readJarText(nested, "fabric.mod.json");
            if (json == null) {
                continue;
            }
            String moduleId = scalar(json, "id");
            if (moduleId != null
                    && NESTED_MODULE_WHITELIST.contains(moduleId)
                    && !LOADERS.containsKey(moduleId)) {
                registerNestedFabricModule(moduleId, loader, nested, json);
            }
        }
    }

    private static void registerNestedFabricModule(String moduleId, URLClassLoader loader,
                                                   Path nested, String json) {
        if (LOADERS.containsKey(moduleId)) {
            return;
        }
        String version = scalar(json, "version");
        VERSIONS.put(moduleId, version == null ? "0" : version);
        PLATFORMS.put(moduleId, "fabric");
        DEPENDS.put(moduleId, jsonDepends(json));
        recordExtraEntrypoints(moduleId, json);
        LOADERS.put(moduleId, loader);
        registerAccessWidener(nested, json);

        List<Runnable> actions = new ArrayList<>();
        List<Runnable> clientActions = new ArrayList<>();
        List<String> mainEps = entrypointArray(json, "\"main\"");
        List<String> clientEps = entrypointArray(json, "\"client\"");
        if (mainEps.isEmpty() && !clientEps.isEmpty()) {
            CLIENT_ONLY.add(moduleId);
        }
        for (String ep : mainEps) {
            Runnable r = entryAction(moduleId, loader, ep, "onInitialize");
            if (r != null) {
                actions.add(r);
            }
        }
        for (String ep : clientEps) {
            Runnable r = entryAction(moduleId, loader, ep, "onInitializeClient");
            if (r != null) {
                clientActions.add(r);
            }
        }
        if (!actions.isEmpty()) {
            ENTRIES.put(moduleId, actions);
        }
        if (!clientActions.isEmpty()) {
            CLIENT_ENTRIES.put(moduleId, clientActions);
        }

        System.out.println("[loader] registering nested Fabric module " + moduleId
                + " from " + nested.getFileName());
        registerRealMixins(moduleId, loader, nested, json);
    }

    private static String readJarText(Path jar, String entryName) {
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry entry = zf.getEntry(entryName);
            if (entry == null) {
                return null;
            }
            try (InputStream in = zf.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            return null;
        }
    }

    private static void loadEmbeddedParticlesModule(Path modsDir) {        Path nested = modsDir.getParent() == null ? null
                : modsDir.getParent().resolve("mcbridge").resolve("nested");
        if (nested == null || !Files.isDirectory(nested)) {
            return;
        }
        // 这个模块依赖 fabric-api 的 base/networking 类；没有 fabric-api 时
        // 强行加载只会把 BlockParticleOptionExtension 接口挂到 BlockParticleOption，
        // 随后 ParticleTypes.<clinit> 找不到接口类，整个 Bootstrap 直接崩。
        boolean hasFabricApi = false;
        try (Stream<Path> s = Files.list(modsDir)) {
            hasFabricApi = s.anyMatch(p -> p.getFileName().toString().startsWith("fabric-api"));
        } catch (IOException ignored) {
        }
        if (!hasFabricApi) {
            System.out.println("[loader] embedded particles module skipped: fabric-api not present");
            return;
        }
        try (Stream<Path> s = Files.list(nested)) {
            s.filter(p -> p.getFileName().toString().contains("fabric-particles-v1"))
                    .sorted()
                    .forEach(p -> {
                        System.out.println("[loader] loading embedded particles module "
                                + p.getFileName());
                        loadJar(p);
                    });
        } catch (IOException e) {
            System.out.println("[loader] particles module listing failed: " + e);
        }
    }

    private static void loadEmbeddedModelLoadingModule(Path modsDir) {
        Path nested = modsDir.getParent() == null ? null
                : modsDir.getParent().resolve("mcbridge").resolve("nested");
        if (nested == null || !Files.isDirectory(nested)) {
            System.out.println("[loader] model-loading module: nested dir not found: " + nested);
            return;
        }
        try (Stream<Path> s = Files.list(nested)) {
            s.filter(p -> p.getFileName().toString().contains("fabric-model-loading-api"))
                    .sorted()
                    .forEach(p -> {
                        System.out.println("[loader] loading embedded model module "
                                + p.getFileName());
                        loadJar(p);
                    });
        } catch (IOException e) {
            System.out.println("[loader] model-loading module listing failed: " + e);
        }
    }

    /** 把一个 entrypoint 解析成延迟执行的 Runnable；解析失败只记 problem，不中断扫描。 */
    private static Runnable entryAction(String id, URLClassLoader loader, String ep,
                                        String defaultMethod) {
        int sep = ep.indexOf("::");
        String cls = sep < 0 ? ep : ep.substring(0, sep);
        String mth = sep < 0 ? defaultMethod : ep.substring(sep + 2);
        try {
            Class<?> c = loader.loadClass(cls);
            Method m = c.getMethod(mth);
            // 字符串入口（a.b.C::m）是静态方法，ModInitializer.onInitialize 是实例方法 ——
            // 两种约定都得吃得下，否则对实例方法传 null 会在 JDK 26 上直接 NPE。
            // 实例延迟到真正阶段再构造：Twilight Forest 的构造/静态块会碰
            // Items / BuiltInRegistries，扫描阶段提前 newInstance 会撞
            // "Not bootstrapped (called from registry minecraft:game_event)"。
            return () -> {
                // 真 Fabric 在跑模组入口时会把线程上下文类加载器切成该模组的
                // loader。Sodium 的 Services.load 就靠这个找到 jar 里的
                // META-INF/services/* 提供者；不切的话 ServiceLoader 只在
                // 系统 classpath 里找，会报 "Failed to load service"。
                ClassLoader previous = Thread.currentThread().getContextClassLoader();
                Thread.currentThread().setContextClassLoader(loader);
                try {
                    Object instance = Modifier.isStatic(m.getModifiers()) ? null
                            : c.getDeclaredConstructor().newInstance();
                    m.invoke(instance);
                } catch (Throwable e) {
                    System.out.println("[loader] " + id + " entrypoint threw:");
                    e.printStackTrace(System.out);
                } finally {
                    Thread.currentThread().setContextClassLoader(previous);
                }
            };
        } catch (Throwable e) {
            // NoClassDefFoundError / NoSuchMethodError 都是 Error，不是 Exception。
            // 社区模组缺一个 API 时，不能让它把整轮扫描带走 —— 记成 problem，
            // 其它模组继续加载，报告里能看见是谁缺了什么。
            Throwable cause = e.getCause() == null ? e : e.getCause();
            PROBLEMS.add(id + " -> " + cls + "." + mth + ": " + cause);
            System.out.println("[loader] entrypoint failed: " + id + " -> "
                    + cls + "." + mth + ": " + cause);
            return null;
        }
    }

    /**
     * Sodium 必须先扫：它的 DebugScreenEntriesAccessor 要赶在 Screen 类
     * 被 Fabric Screen API 的 ScreenMixin 提前载入之前登记好。
     * Fabric API 的 ScreenMixin 要在 ModMenu 配置之前登记：注册 ModMenu
     * 的 MixinTitleScreen 时 JVM 会先解析 TitleScreen/Screen，若 Screen
     * 还没被 ScreenMixin 改写，ModMenu 的 Screens.getWidgets 就会 cast 失败。
     */
    private static int compareScanOrder(Path a, Path b) {
        String an = a.getFileName().toString().toLowerCase();
        String bn = b.getFileName().toString().toLowerCase();
        int ap = scanPriority(an);
        int bp = scanPriority(bn);
        if (ap != bp) {
            return Integer.compare(ap, bp);
        }
        return a.compareTo(b);
    }

    private static int scanPriority(String name) {
        if (name.contains("sodium")) {
            return 0;
        }
        if (name.contains("fabric-api-0.")) {
            return 1;
        }
        if (name.contains("modmenu")) {
            return 2;
        }
        return 3;
    }

    /** 扫 mods 目录，把每个 jar 里的 entrypoint 抓成可执行的 Runnable。 */
    public static void scan(Path modsDir) {        if (modsDir == null || !Files.isDirectory(modsDir)) {
            System.out.println("[loader] no mods directory: " + modsDir);
            LoadingScreen.update(48, "No mods directory", String.valueOf(modsDir));
            return;
        }
        modsRoot = modsDir;
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> s = Files.list(modsDir)) {
            s.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .sorted(ModLoader::compareScanOrder)
                    .forEach(jars::add);
        } catch (IOException e) {
            System.out.println("[loader] cannot list " + modsDir + ": " + e);
            return;
        }
        // 先把所有顶层 Fabric 模组的 mixin 配置登记进 Mixins，再加载任何入口类。
        // 入口类（例如 ForgeConfigAPIPort 的 main）在 loadJar 里会被 Class.forName，
        // 这会触发第一次 Mixin transform；MixinProcessor 在那一刻就选定 pendingConfigs。
        // Iris 排在 ForgeConfigAPIPort 后面，旧流程下它的 7 个配置来不及进入选择集，
        // 于是只打印 config registered、永远不会 apply。
        preRegisterMixinConfigs(jars);
        // 顶层 Access Widener 必须先于任何目标类预加载；ForgeConfigAPIPort
        // 需要把 ServerCommonPacketListenerImpl.connection 放宽为 public。
        preRegisterAccessWideners(jars);
        // 少数模组把自己的 AW 规则漏了；这里补已知的宿主成员。
        registerKnownAccessWideners();
        // 所有嵌套模块的 mixin 配置必须在第一次 transform 前登记完。
        preRegisterWhitelistedNestedModules(jars);
        preloadServerNetworkingTargets();
        registerSodiumViewAreaFix();
        int jarIndex = 0;
        for (Path jar : jars) {
            jarIndex++;
            LoadingScreen.update(38 + (jars.isEmpty() ? 0 : 10 * jarIndex / jars.size()),
                    "Scanning mods", jarIndex + "/" + jars.size() + "  " + jar.getFileName());
            LoadingScreen.log("scan " + jar.getFileName());
            loadJar(jar);
        }
        LoadingScreen.update(48, "Mods scanned", jars.size() + " jar(s), "
                + ENTRIES.size() + " mod(s), " + PROBLEMS.size() + " problem(s)");
        // Fabric API 的粒子模块负责把自定义 ParticleOptions 的 sprite set
        // 挂到 ParticleResources 上；不载入它，TF 树叶粒子会在 sprites=null 处崩。
        loadEmbeddedParticlesModule(modsDir);
        ensureModMenuIcon(modsDir);
        System.out.println("[loader] scanned " + jars.size() + " jar(s), "
                + ENTRIES.size() + " mod(s), " + PROBLEMS.size() + " problem(s)");
        for (String p : PROBLEMS) {
            System.out.println("[loader] skipped " + p);
        }
        writeReport(modsDir, jars.size());
    }

    /**
     * 顶层 Fabric 模组的 mixin 配置预登记。
     *
     * <p>不能在 loadJar 里一边加载入口类一边登记配置：入口类的 Class.forName
     * 会提前触发第一次 Mixin transform，MixinProcessor 此时就把 pendingConfigs
     * 选定了，后面才读到的配置不会再被 apply。这里先只做元数据读取和配置登记，
     * 不碰任何 Minecraft / 模组入口类。</p>
     */
    private static void preRegisterMixinConfigs(List<Path> jars) {
        int count = 0;
        for (Path jar : jars) {
            String json = null;
            try (ZipFile zf = new ZipFile(jar.toFile())) {
                ZipEntry fabric = zf.getEntry("fabric.mod.json");
                if (fabric == null) {
                    continue;
                }
                try (InputStream in = zf.getInputStream(fabric)) {
                    json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            } catch (IOException e) {
                System.out.println("[loader] pre-register skipped " + jar.getFileName() + ": " + e);
                continue;
            }
            String id = scalar(json, "id");
            List<String> configs = jsonStringArray(json, "mixins");
            if (id == null || configs.isEmpty()) {
                continue;
            }
            try {
                List<URL> urls = new ArrayList<>();
                urls.add(jar.toUri().toURL());
                urls.addAll(extractNestedJars(jar, json));
                URLClassLoader loader = new MixinAwareLoader(
                        urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader());
                for (String cfg : configs) {
                    registerMixinConfig(id, cfg, loader, jar);
                    count++;
                }
            } catch (IOException e) {
                System.out.println("[loader] pre-register failed " + jar.getFileName() + ": " + e);
            }
        }
        System.out.println("[loader] pre-registered " + count
                + " top-level mixin config(s) before entrypoints");
    }

    /**
     * 落一份给人看的报告：<game>/logs/mcbridge-report.txt。
     * 日志是给断言用的，报告是给玩家/排查用的 —— 一眼看到哪些 jar 真成了模组、
     * 哪些处理类被跳过、注入了多少个目标。
     */
    private static void writeReport(Path modsDir, int jarCount) {
        try {
            Path logs = modsDir.getParent() == null ? modsDir : modsDir.getParent().resolve("logs");
            Files.createDirectories(logs);
            List<String> lines = new ArrayList<>();
            lines.add("mcbridge in-process loader report");
            lines.add("mods dir : " + modsDir);
            lines.add("scanned  : " + jarCount + " jar(s), " + ENTRIES.size() + " mod(s)");
            for (String id : ENTRIES.keySet()) {
                URLClassLoader l = LOADERS.get(id);
                String src = "?";
                try {
                    if (l != null && l.getURLs().length > 0) {
                        src = Path.of(l.getURLs()[0].toURI()).getFileName().toString();
                    }
                } catch (Throwable ignored) {
                }
                lines.add("  mod " + id + " -> " + src);
            }
            lines.add("problems : " + (PROBLEMS.isEmpty() ? "none" : String.join(" | ", PROBLEMS)));
            lines.add("mixins   : " + SPECS.size() + " target class(es), " + HOOKS.size() + " hook(s)");
            int redirectSites = REDIRECTS.values().stream().mapToInt(List::size).sum();
            lines.add("redirects: " + REDIRECTS.size() + " target class(es), "
                    + redirectSites + " call site(s)");
            int modifySites = MODIFYARGS.values().stream().mapToInt(List::size).sum();
            lines.add("modifyarg: " + MODIFYARGS.size() + " target class(es), "
                    + modifySites + " call site(s)");
            Path out = logs.resolve("mcbridge-report.txt");
            Files.write(out, lines);
            System.out.println("[loader] report -> " + out);
        } catch (Throwable t) {
            System.out.println("[loader] report failed: " + t);
        }
    }

    /** 诊断报告用：每个 mod 的 {加载器, id, 版本, jar}，按加载器/id 排序。 */
    public static List<String[]> modSnapshot() {
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, URLClassLoader> e : LOADERS.entrySet()) {
            String id = e.getKey();
            String jar = "?";
            try {
                URL[] urls = e.getValue() == null ? new URL[0] : e.getValue().getURLs();
                if (urls.length > 0) {
                    Path p = Path.of(urls[0].toURI());
                    Path parent = p.getParent();
                    jar = (parent == null ? "" : parent.getFileName() + "/") + p.getFileName();
                }
            } catch (Throwable ignored) {
            }
            String version = VERSIONS.get(id);
            out.add(new String[]{
                    PLATFORMS.getOrDefault(id, "?"), id,
                    version == null ? "" : version, jar});
        }
        out.sort((a, b) -> {
            int c = a[0].compareTo(b[0]);
            return c != 0 ? c : a[1].compareTo(b[1]);
        });
        return out;
    }

    /** 扫描期的全部问题（mixin 跳过、入口构造失败、清单缺失……）。 */
    public static List<String> problemSnapshot() {
        return new ArrayList<>(PROBLEMS);
    }

    /** {mixin 目标类, hook 数, redirect 站点, modifyarg 站点, 接口桥}。 */
    public static int[] mixinStats() {
        int redirects = 0;
        for (List<String[]> v : REDIRECTS.values()) {
            redirects += v.size();
        }
        int modifyargs = 0;
        for (List<String[]> v : MODIFYARGS.values()) {
            modifyargs += v.size();
        }
        return new int[]{SPECS.size(), HOOKS.size(), redirects, modifyargs, INTERFACE_BRIDGES.size()};
    }

    /**
     * Forge / NeoForge 格式：元数据在 META-INF/mods.toml。
     * 真 Forge 靠 @Mod 注解找入口，这里读 toml 里的 entrypoint 字段 ——
     * 同样的 jar 结构，不同的入口约定。
     */
    private static void loadForgeJar(Path jar, String toml, String label) {
        String id = tomlValue(toml, "modId");
        if (id == null) {
            PROBLEMS.add(jar.getFileName() + ": no modId");
            return;
        }
        String tomlVersion = tomlValue(toml, "version");
        VERSIONS.put(id, tomlVersion == null ? "0" : tomlVersion);
        String tomlName = tomlValue(toml, "displayName");
        DISPLAY_NAMES.put(id, tomlName == null ? id : tomlName);
        String ep = tomlValue(toml, "entrypoint");
        URLClassLoader loader;
        try {
            List<URL> urls = new ArrayList<>();
            urls.add(jar.toUri().toURL());
            // Forge / NeoForge 的 jar-in-jar 走另一份清单：
            //   META-INF/jarjar/metadata.json -> {"jars":[{"path":"META-INF/jarjar/x.jar", ...}]}
            // 和 Fabric 的 "jars" 目的一样，内层 jar 必须进 classpath，否则入口类
            // 一引到捆进来的库就 NoClassDefFoundError。
            urls.addAll(extractJars(jar, jarJarEntries(jar), jar.getFileName().toString()));
            loader = new MixinAwareLoader(urls.toArray(new URL[0]),
                    ClassLoader.getSystemClassLoader());
        } catch (IOException e) {
            PROBLEMS.add(id + ": " + e);
            return;
        }

        if (label.contains("neoforge")) {
            NEO_JARS.put(id, jar);
            NEO_SUBSCRIBERS.put(id, scanNeoSubscribers(jar));
        }
        if (!"fabric.mod.json".equals(label)) {
            loadAccessTransformers(jar);
        }
        // 我们的演示清单早期为了验证方便写了一个自定义键，两条路现在都认：
        // 有 entrypoint 就按它调方法；没有就扫 jar 里的 @Mod 类，届时构造它。
        // Xaero's Minimap 这类纯 Mixin Forge Mod 没有 @Mod 类，入口信息只在
        // MANIFEST.MF 的 MixinConfigs 里。不能把它当成"无入口"跳过。
        List<String> mixinConfigs = manifestMixinConfigs(jar);
        if (ep == null) {
            String modClass = findModClass(jar, id);
            if (modClass == null) {
                if (!mixinConfigs.isEmpty()) {
                    LOADERS.put(id, loader);
                    PLATFORMS.put(id, label.contains("neoforge") ? "neoforge" : "forge");
                    DEPENDS.put(id, tomlDepends(toml, id));
                    registerRealMixins(id, loader, jar, mixinJson(mixinConfigs));
                    System.out.println("[loader] registered mixin-only " + id
                            + " (" + label + ", " + mixinConfigs.size() + " config(s)) from "
                            + jar.getFileName());
                    return;
                }
                PROBLEMS.add(id + ": no entrypoint and no @Mod class in " + label);
                return;
            }
            ENTRIES.put(id, List.of(() -> {
                try {
                    Class<?> c = loader.loadClass(modClass.replace('/', '.'));
                    instantiateMod(c);
                    System.out.println("[loader] " + id + " @Mod constructor finished");
                } catch (Throwable t) {
                    Throwable cause = t.getCause() == null ? t : t.getCause();
                    PROBLEMS.add(id + ": @Mod constructor failed: " + cause);
                    System.out.println("[loader] " + id + " @Mod constructor failed: " + cause);
                    cause.printStackTrace(System.out);
                }
            }));
            LOADERS.put(id, loader);
            PLATFORMS.put(id, label.contains("neoforge") ? "neoforge" : "forge");
            DEPENDS.put(id, tomlDepends(toml, id));
            if (!mixinConfigs.isEmpty()) {
                registerRealMixins(id, loader, jar, mixinJson(mixinConfigs));
            }
            System.out.println("[loader] loaded " + id + " (" + label + ", @Mod " + modClass
                    + ") from " + jar.getFileName());
            return;
        }

        int sep = ep.indexOf("::");
        String cls = sep < 0 ? ep : ep.substring(0, sep);
        String mth = sep < 0 ? "onInitialize" : ep.substring(sep + 2);
        try {
            Class<?> c = loader.loadClass(cls);
            Method m = c.getMethod(mth);
            // 入口实例必须延迟到真正 startAll 时再构造：Twilight Forest 这类
            // 大型 Fabric Mod 在构造函数/静态块里就会碰 Items、BuiltInRegistries，
            // 扫描阶段提前 newInstance 会直接撞 "Not bootstrapped"。
            ENTRIES.put(id, List.of(() -> {
                try {
                    Object instance = Modifier.isStatic(m.getModifiers()) ? null
                            : c.getDeclaredConstructor().newInstance();
                    m.invoke(instance);
                } catch (Throwable e) {
                    System.out.println("[loader] " + id + " entrypoint threw:");
                    e.printStackTrace(System.out);
                }
            }));
            LOADERS.put(id, loader);
            PLATFORMS.put(id, label.contains("neoforge") ? "neoforge" : "forge");
            DEPENDS.put(id, tomlDepends(toml, id));
            System.out.println("[loader] loaded " + id + " (" + label + ") from " + jar.getFileName());
        } catch (Exception e) {
            PROBLEMS.add(id + " -> " + cls + "." + mth + ": " + e);
        }
    }

    /**
     * Forge / NeoForge 的 @Mod 构造器参数注入。
     * 26.3 的真实 Mod 常见签名：
     *   Forge：NoChatReports(FMLJavaModLoadingContext)
     *   NeoForge：CherishedWorlds(IEventBus)
     * 也兼容 (IEventBus, ModContainer)、(Dist) 这些常见组合。
     */
    private static Object instantiateMod(Class<?> c) throws Exception {
        for (java.lang.reflect.Constructor<?> ctor : c.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            Object[] args = new Object[params.length];
            boolean supported = true;
            for (int i = 0; i < params.length; i++) {
                String name = params[i].getName();
                if ("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext".equals(name)) {
                    args[i] = Class.forName(name).getMethod("get").invoke(null);
                } else if ("net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext".equals(name)) {
                    args[i] = Class.forName(name).getMethod("get").invoke(null);
                } else if ("net.minecraftforge.eventbus.api.bus.EventBus".equals(name)
                        || "net.minecraftforge.eventbus.api.IEventBus".equals(name)) {
                    Object ctx = Class.forName("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
                            .getMethod("get").invoke(null);
                    args[i] = ctx.getClass().getMethod("getModEventBus").invoke(ctx);
                } else if ("net.neoforged.bus.api.IEventBus".equals(name)
                        || "net.neoforged.bus.api.EventBus".equals(name)) {
                    Object ctx = Class.forName("net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext")
                            .getMethod("get").invoke(null);
                    args[i] = ctx.getClass().getMethod("getModEventBus").invoke(ctx);
                } else if ("net.minecraftforge.fml.ModContainer".equals(name)) {
                    args[i] = Class.forName(name).getField("INSTANCE").get(null);
                } else if ("net.neoforged.fml.ModContainer".equals(name)) {
                    args[i] = Class.forName(name).getField("INSTANCE").get(null);
                } else if ("net.minecraftforge.api.distmarker.Dist".equals(name)) {
                    args[i] = Enum.valueOf((Class) params[i], "CLIENT");
                } else if ("net.neoforged.api.distmarker.Dist".equals(name)) {
                    args[i] = Enum.valueOf((Class) params[i], "CLIENT");
                } else {
                    supported = false;
                    break;
                }
            }
            if (!supported) {
                continue;
            }
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        }
        // 没有可注入的构造器时退回无参；保留原来的报错方式。
        java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    /** 从 jar 的 MANIFEST.MF 读 MixinConfigs（Forge 的纯 Mixin Mod 用它声明配置）。 */
    private static List<String> manifestMixinConfigs(Path jar) {
        List<String> out = new ArrayList<>();
        try (JarFile jf = new JarFile(jar.toFile())) {
            java.util.jar.Manifest mf = jf.getManifest();
            if (mf == null) {
                return out;
            }
            String value = mf.getMainAttributes().getValue("MixinConfigs");
            if (value == null) {
                return out;
            }
            for (String s : value.split(",")) {
                String v = s.trim();
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        } catch (IOException e) {
            PROBLEMS.add(jar.getFileName() + ": manifest mixins -> " + e);
        }
        return out;
    }

    private static String mixinJson(List<String> configs) {
        StringBuilder sb = new StringBuilder("{\"mixins\":[");
        for (int i = 0; i < configs.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(configs.get(i)).append('"');
        }
        return sb.append("]}").toString();
    }

    /** 从 toml 里取一个 key = "value" 的标量。够用就行。 */
    private static String tomlValue(String toml, String key) {
        for (String line : toml.split("\n")) {
            String s = line.trim();
            if (s.startsWith(key)) {
                int eq = s.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                String v = s.substring(eq + 1).trim();
                // mods.toml 常写 modId = "x" #mandatory；先把引号外的行尾注释切掉。
                boolean inQuote = false;
                char quote = 0;
                for (int i = 0; i < v.length(); i++) {
                    char ch = v.charAt(i);
                    if (ch == '"' || ch == '\'') {
                        if (!inQuote) {
                            inQuote = true;
                            quote = ch;
                        } else if (ch == quote) {
                            inQuote = false;
                        }
                    } else if (ch == '#' && !inQuote) {
                        v = v.substring(0, i).trim();
                        break;
                    }
                }
                if (v.length() > 1 && (v.startsWith("\"") && v.endsWith("\"")
                        || v.startsWith("'") && v.endsWith("'"))) {
                    return v.substring(1, v.length() - 1);
                }
                return v;
            }
        }
        return null;
    }

    /**
     * 解析 fabric.mod.json 的 accessWidener 文件，把规则挂到目标类上。
     * Transformer 在类加载时应用：accessible 改 public，extendable 去 final，
     * mutable field 去 final。只处理 v1/v2 的 class/method/field 三类。
     */
    private static void registerAccessWidener(Path jar, String json) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"accessWidener\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (!m.find()) {
            return;
        }
        String entryName = m.group(1);
        String awKey = jar.toAbsolutePath() + "#" + entryName;
        if (!REGISTERED_AW.add(awKey)) {
            return;
        }
        int added = 0;
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry e = zf.getEntry(entryName);
            if (e == null) {
                System.out.println("[loader] access widener missing: " + entryName
                        + " in " + jar.getFileName());
                return;
            }
            String text;
            try (InputStream in = zf.getInputStream(e)) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            for (String line : text.split("\\R")) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("accessWidener")) {
                    continue;
                }
                String[] p = line.split("\\s+");
                if (p.length < 3) {
                    continue;
                }
                String kind = p[0];
                String type = p[1];
                if (!(kind.equals("accessible") || kind.equals("extendable")
                        || kind.equals("mutable"))) {
                    continue;
                }
                if (!(type.equals("class") || type.equals("method") || type.equals("field"))) {
                    continue;
                }
                String target = p[2].replace('.', '/');
                String name = p.length > 3 ? p[3] : "";
                String desc = p.length > 4 ? p[4] : "";
                AW_RULES.computeIfAbsent(target, k -> new ArrayList<>())
                        .add(new String[]{kind, type, name, desc});
                added++;
            }
        } catch (IOException ex) {
            System.out.println("[loader] access widener failed: " + entryName + ": " + ex);
            return;
        }
        System.out.println("[loader] access widener " + entryName + " -> " + added + " rule(s)");
    }

    private static void loadJar(Path jar) {
        String json = null;
        String toml = null;
        String tomlLabel = "mods.toml";
        boolean wantForge = "forge".equalsIgnoreCase(PLATFORM)
                || "neoforge".equalsIgnoreCase(PLATFORM);
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry fabric = zf.getEntry("fabric.mod.json");
            ZipEntry neo = zf.getEntry("META-INF/neoforge.mods.toml");
            ZipEntry forge = zf.getEntry("META-INF/mods.toml");

            // 多加载器 jar：Forge/NeoForge 模式下 Forge 清单优先。
            // 纯 Fabric jar 没有这些清单，仍会落回 fabric.mod.json。
            ZipEntry t = null;
            String label = null;
            if (wantForge) {
                if ("neoforge".equalsIgnoreCase(PLATFORM) && neo != null) {
                    t = neo;
                    label = "neoforge.mods.toml";
                } else if (forge != null) {
                    t = forge;
                    label = "mods.toml";
                } else if (neo != null) {
                    t = neo;
                    label = "neoforge.mods.toml";
                }
            }
            if (t == null && fabric == null) {
                // NeoForge 1.21+ 把清单改名成 neoforge.mods.toml，Forge 还是 mods.toml。
                // 两种都认 —— 这就是"三合一"在元数据层的样子。
                t = neo != null ? neo : forge;
                label = neo != null ? "neoforge.mods.toml" : "mods.toml";
            }
            if (t != null) {
                try (InputStream in = zf.getInputStream(t)) {
                    toml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                tomlLabel = label == null ? "mods.toml" : label;
            } else if (fabric != null) {
                try (InputStream in = zf.getInputStream(fabric)) {
                    json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            } else {
                PROBLEMS.add(jar.getFileName() + ": no metadata (fabric.mod.json / "
                        + "META-INF/mods.toml / META-INF/neoforge.mods.toml)");
                return;
            }
        } catch (IOException e) {
            PROBLEMS.add(jar.getFileName() + ": " + e);
            return;
        }
        if (toml != null) {
            loadForgeJar(jar, toml, tomlLabel);
            return;
        }
        String id = scalar(json, "id");
        if (id == null) {
            PROBLEMS.add(jar.getFileName() + ": no id");
            return;
        }
        registerAccessWidener(jar, json);
        String version = scalar(json, "version");
        VERSIONS.put(id, version == null ? "0" : version);
        String displayName = scalar(json, "name");
        DISPLAY_NAMES.put(id, displayName == null ? id : displayName);
        PLATFORMS.put(id, "fabric");
        recordExtraEntrypoints(id, json);
        List<String> eps = entrypointArray(json, "\"main\"");
        List<String> clientEps = entrypointArray(json, "\"client\"");
        boolean mixinOnly = eps.isEmpty() && clientEps.isEmpty();
        if (mixinOnly) {
            // FerriteCore 这类库没有 main/client 入口，只靠 mixins.json 工作。
            // 以前这里直接 return，导致它的 Mixin 一条都没注册。入口为空不是错误，
            // 只要还有 mixins 就继续建 loader、注册 Mixin。
            System.out.println("[loader] " + id + " has no entrypoint, loading mixins only");
        }

        URLClassLoader loader;
        List<URL> nestedUrls = new ArrayList<>();
        try {
            List<URL> urls = new ArrayList<>();
            urls.add(jar.toUri().toURL());
            // jar-in-jar：fabric.mod.json 的 "jars": [{"file": "META-INF/jars/x.jar"}]。
            // 真实模组常用它捆第三方库；不把嵌套 jar 加进 classpath 的话，
            // 入口类一引到库里的类就 NoClassDefFoundError。
            nestedUrls.addAll(extractNestedJars(jar, json));
            urls.addAll(nestedUrls);
            loader = new MixinAwareLoader(urls.toArray(new URL[0]),
                    ClassLoader.getSystemClassLoader());
        } catch (IOException e) {
            PROBLEMS.add(id + ": " + e);
            return;
        }

        List<Runnable> actions = new ArrayList<>();
        List<Runnable> clientActions = new ArrayList<>();
        boolean clientEntry = eps.isEmpty() && !clientEps.isEmpty();
        if (clientEntry) {
            CLIENT_ONLY.add(id);
        }
        for (String ep : eps) {
            Runnable r = entryAction(id, loader, ep, "onInitialize");
            if (r != null) {
                actions.add(r);
            }
        }
        for (String ep : clientEps) {
            Runnable r = entryAction(id, loader, ep, "onInitializeClient");
            if (r != null) {
                clientActions.add(r);
            }
        }
        if (!clientActions.isEmpty()) {
            CLIENT_ENTRIES.put(id, clientActions);
        }
        if (!actions.isEmpty()) {
            ENTRIES.put(id, actions);
            LOADERS.put(id, loader);
            DEPENDS.put(id, jsonDepends(json));
            System.out.println("[loader] loaded " + id + " from " + jar.getFileName());
        } else {
            LOADERS.put(id, loader);
            DEPENDS.put(id, jsonDepends(json));
            System.out.println("[loader] registered mixin-only " + id + " from " + jar.getFileName());
        }
        registerMixins(id, loader, loader == null ? null : mixinSpecs(json));
        // 真 Mixin：fabric.mod.json 里 "mixins": ["xxx.mixins.json"]，配置文件里指到
        // 带 @Mixin / @Inject 注解的处理类。这条路不依赖 mcbridge:mixins 自定义声明。
        registerRealMixins(id, loader, jar, json);
        // Fabric API 自己是 bundle，真正的模块在 META-INF/jars/ 里。
        // ModMenu 的标题界面按钮需要 fabric-screen-api-v1 的 ScreenMixin
        // 把 ScreenExtensions 接口合并进 Screen；这里把该模块的
        // fabric.mod.json + mixin 配置登记到外层 bundle 的同一个 loader。
        registerNestedFabricModules(id, loader, nestedUrls);    }

    /**
     * 真 Mixin 支持（子集）：mixins.json + @Mixin / @Inject / @At。
     *
     * 只做 HEAD / TAIL 两个注入点、只做无参处理方法的 @Inject —— 这是"真注解"，
     * 不是我们自己的声明格式；但 @Redirect / @ModifyVariable / 带 CallbackInfo
     * 的处理方法仍然跳过并打印，免得把"没支持"伪装成"支持了"。
     *
     * 目标方法的描述符有两种来源：声明成 "run()V" 就直接用；只写 "run" 就去
     * 目标类的字节里按名字找 —— 这正是真 Mixin 允许的两种写法。
     */
    /**
     * @Mixin 类实现的接口（例如 Sodium 的 LevelRendererExtension）在真 Mixin 里会
     * 合并到目标类。这里把接口和它的抽象方法登记成目标类的桥；桥方法运行时
     * 反射到同一个共享 mixin 实例，@Unique 字段就能像真 Mixin 那样被所有钩子看到。
     */
    private static void registerInterfaceBridges(String mixinClass, byte[] mixinBytes,
                                                 URLClassLoader loader, List<String> targets) {
        MIXIN_LOADERS.put(mixinClass, loader);
        List<String> interfaces;
        try {
            interfaces = ClassFile.parse(mixinBytes).interfaceNames();
        } catch (Throwable t) {
            System.out.println("[loader] interface scan failed for " + mixinClass + ": " + t);
            return;
        }
        for (String iface : interfaces) {
            collectInterfaceBridges(iface, mixinClass, targets, loader,
                    new java.util.HashSet<>());
        }
    }

    /** 递归收集接口及其父接口的方法；只读直接接口会漏掉 ModelQuadView#sodium$getX 这类桥。 */
    private static void collectInterfaceBridges(String iface, String mixinClass,
                                                List<String> targets, URLClassLoader loader,
                                                java.util.Set<String> visited) {
        if (!visited.add(iface)) {
            return;
        }
        byte[] ib;
        try (InputStream in = loader.getResourceAsStream(iface + ".class")) {
            if (in == null) {
                return;
            }
            ib = in.readAllBytes();
        } catch (IOException e) {
            return;
        }
        ClassFile cf = ClassFile.parse(ib);
        for (String parent : cf.interfaceNames()) {
            collectInterfaceBridges(parent, mixinClass, targets, loader, visited);
        }
        for (String[] m : cf.methods()) {
            int flags = Integer.parseInt(m[2]);
            if ((flags & 0x0401) != 0x0401) {     // public abstract
                continue;
            }
            for (String target : targets) {
                if (hasMethodInHierarchy(target, m[0], m[1])) {
                    // 目标类或父类已经有同签名方法（例如 ServerLevel 继承 Level#registryAccess）。
                    // 再往目标类塞一个 callMixin 桥会覆盖真实实现，还会强迫实例化
                    // 一个带参构造器的 abstract mixin，必炸。
                    System.out.println("[loader] @Mixin interface bridge skipped "
                            + target.replace('/', '.') + "#" + m[0] + m[1]
                            + " (already inherited)");
                    continue;
                }
                INTERFACE_BRIDGES.computeIfAbsent(target, k -> new ArrayList<>())
                        .add(new String[]{iface, mixinClass, m[0], m[1]});
            }
            System.out.println("[loader] @Mixin interface bridge " + iface.replace('/', '.')
                    + "#" + m[0] + m[1] + " -> " + mixinClass);
        }
    }

    /** 目标类、父类、接口里是否已有 name+desc（只读 class 资源，不提前加载类）。 */
    private static boolean hasMethodInHierarchy(String internalName, String name, String desc) {
        return hasMethodInType(internalName, name, desc, new java.util.HashSet<>());
    }

    private static boolean hasMethodInType(String internalName, String name, String desc,
                                           java.util.Set<String> seen) {
        if (internalName == null || "java/lang/Object".equals(internalName) || !seen.add(internalName)) {
            return false;
        }
        try (InputStream in = openClassResource(internalName)) {
            if (in == null) {
                return false;
            }
            ClassFile cf = ClassFile.parse(in.readAllBytes());
            for (String[] m : cf.methods()) {
                if (name.equals(m[0]) && desc.equals(m[1])) {
                    return true;
                }
            }
            // 接口 default 方法（LevelReader#getMinY 这类）也算已有实现。
            for (String itf : cf.interfaceNames()) {
                if (hasMethodInType(itf, name, desc, seen)) {
                    return true;
                }
            }
            return hasMethodInType(cf.superName(), name, desc, seen);
        } catch (Throwable t) {
            return false;
        }
    }

    private static InputStream openClassResource(String internalName) {
        ClassLoader sys = ClassLoader.getSystemClassLoader();
        InputStream in = sys == null ? null : sys.getResourceAsStream(internalName + ".class");
        if (in != null) {
            return in;
        }
        ClassLoader ctx = Thread.currentThread().getContextClassLoader();
        return ctx == null ? null : ctx.getResourceAsStream(internalName + ".class");
    }

    /** 目标类要补的接口桥。 */
    public static List<String[]> interfaceBridgesFor(String internalName) {
        return INTERFACE_BRIDGES.getOrDefault(internalName, List.of());
    }

    /**
     * 这些 mixin 的 handler 依赖我们能正确桥接 @Shadow，但当前桥接只能取到
     * redirect 调用点的参数，拿不到目标实例；强行注入会把区块生成任务卡死。
     * 先整体跳过，保留原版路径，保证混加时世界能加载。
     */
    private static boolean isBrokenBridgeMixin(String full) {
        return full.startsWith("net.caffeinemc.mods.lithium.mixin.shapes.precompute_shape_arrays.")
                || full.startsWith("net.caffeinemc.mods.lithium.mixin.entity.inactive_navigations.")
                || full.startsWith("net.caffeinemc.mods.lithium.mixin.world.block_entity_ticking.world_border.")
                || full.startsWith("net.caffeinemc.mods.lithium.mixin.ai.task.memory_changes.")
                || full.equals("net.caffeinemc.mods.lithium.mixin.chunk.no_locking.LevelChunkSectionMixin")
                || full.equals("net.caffeinemc.mods.lithium.mixin.util.block_tracking.LevelChunkSectionMixin")
                || full.equals("net.caffeinemc.mods.lithium.mixin.world.chunk_ticking.random_block_ticking.LevelChunkSectionMixin")
                || full.equals("net.caffeinemc.mods.lithium.mixin.world.inline_height.LevelMixin");
    }

    private static void registerRealMixins(String id, URLClassLoader loader, Path jar, String json) {
        List<String> configs = jsonStringArray(json, "mixins");
        if (configs.isEmpty()) {
            return;
        }
        if (MixinBridge.isReal()) {
            // 真实 SpongePowered Mixin 接管：不再走下面那套自研子集。
            // ModWeft 只负责把“配置属于哪个 mod / 哪个类加载器”告诉 MixinService。
            for (String cfg : configs) {
                registerMixinConfig(id, cfg, loader, jar);
            }
            return;
        }
        for (String cfg : configs) {
            try (ZipFile zf = new ZipFile(jar.toFile())) {
                ZipEntry ce = zf.getEntry(cfg);
                if (ce == null) {
                    PROBLEMS.add(id + ": mixin config missing " + cfg);
                    continue;
                }
                String text = new String(zf.getInputStream(ce).readAllBytes(), StandardCharsets.UTF_8);
                String pkg = scalar(text, "package");
                if (pkg == null) {
                    PROBLEMS.add(id + ": " + cfg + " has no package");
                    continue;
                }
                List<String> classes = new ArrayList<>();
                classes.addAll(jsonStringArray(text, "mixins"));
                classes.addAll(jsonStringArray(text, "client"));
                classes.addAll(jsonStringArray(text, "server"));
                for (String simple : classes) {
                    String full = pkg + "." + simple;
                    if (isBrokenBridgeMixin(full)) {
                        System.out.println("[loader] mixin fallback skipped (unsupported bridge): " + full);
                        continue;
                    }
                    String path = full.replace('.', '/') + ".class";
                    ZipEntry entry = zf.getEntry(path);
                    if (entry == null) {
                        PROBLEMS.add(id + ": mixin class missing " + path + " (in " + cfg + ")");
                        continue;
                    }
                    try {
                        byte[] bytes = zf.getInputStream(entry).readAllBytes();
                        ClassAnnotations.Info info = ClassAnnotations.read(bytes);
                        prepareShadowMethods(full, bytes, info.shadowMethods, info.targets);
                        prepareAccessorMethods(full, bytes, info.accessors, info.targets);
                        prepareInvokerMethods(full, bytes, info.invokers, info.targets);
                        prepareMixinClass(full, bytes);
                        fixKnownFabricAccessors(full);
                        boolean mixinIsInterface = ClassFile.parse(bytes).isInterface();
                        if (mixinIsInterface && (!info.accessors.isEmpty() || !info.invokers.isEmpty())) {
                            for (String target : info.targets) {
                                java.util.Set<String> sigs = new java.util.LinkedHashSet<>();
                                for (ClassAnnotations.Accessor a : info.accessors) {
                                    sigs.add(a.method + a.methodDesc);
                                }
                                for (ClassAnnotations.Invoker iv : info.invokers) {
                                    sigs.add(iv.method + iv.methodDesc);
                                }
                                java.util.Set<String> old = EXTRA_SIGS.get(target);
                                if (old != null && sigs.stream().anyMatch(old::contains)) {
                                    byte[] patched = MIXIN_PATCHES.get(full);
                                    for (String sig : sigs) {
                                        if (!old.contains(sig)) {
                                            continue;
                                        }
                                        int paren = sig.indexOf('(');
                                        String mname = sig.substring(0, paren);
                                        String mdesc = sig.substring(paren);
                                        byte[] nb = patched == null ? null
                                                : ClassFile.parse(patched).makeMethodAbstract(mname, mdesc);
                                        if (nb != null) {
                                            MIXIN_PATCHES.put(full, nb);
                                            patched = nb;
                                            System.out.println("[loader] default method abstracted: "
                                                    + full + "#" + sig + " (target " + target.replace('/', '.') + ")");
                                        }
                                    }
                                }
                                EXTRA_INTERFACES.computeIfAbsent(target, k -> new java.util.LinkedHashSet<>())
                                        .add(full);
                                EXTRA_SIGS.computeIfAbsent(target, k -> new java.util.LinkedHashSet<>())
                                        .addAll(sigs);
                            }
                        }
                        for (String u : info.unsupported) {
                            System.out.println("[loader] mixin unsupported " + u + " in " + full);
                        }
                        if (info.targets.isEmpty()) {
                            PROBLEMS.add(full + ": no @Mixin target");
                            continue;
                        }
                        // @Mixin 允许多个目标（targets 数组）。同一个处理方法对每个目标
                        // 都要登记一条注入 —— 原来只取 targets.get(0)，第二个目标会静默丢。
                        List<String> targets = new ArrayList<>(new java.util.LinkedHashSet<>(info.targets));
                        registerInterfaceBridges(full, bytes, loader, targets);
                        for (String target : targets) {
                            for (ClassAnnotations.Inject inject : info.injections) {
                                registerOneRealInject(id, loader, full, target, inject,
                                        info.shadowFields, info.shadowMethods);
                            }
                            for (ClassAnnotations.Redirect redirect : info.redirects) {
                                registerOneRedirect(id, loader, full, target, redirect);
                            }
                            for (ClassAnnotations.ModifyArg modifyArg : info.modifyArgs) {
                                registerOneModifyArg(id, loader, full, target, modifyArg);
                            }
                        }
                    } catch (Throwable t) {
                        // 社区模组的注解类型比我们的解析器想象的多。一个 mixin 读崩了
                        // 不能把整个 premain 带走，否则游戏连主菜单都到不了。
                        Throwable cause = t.getCause() == null ? t : t.getCause();
                        PROBLEMS.add(id + ": mixin " + full + " skipped: " + cause);
                        System.out.println("[loader] mixin " + full + " skipped: " + cause);
                    }
                }
            } catch (IOException e) {
                PROBLEMS.add(id + ": " + cfg + " -> " + e);
            }
        }
    }

    /**
     * Fabric API 里少数 @Accessor 是 static、目标是 private static final 常量，
     * 加载器的 accessor 桥覆盖不到，类初始化就会抛 UnsupportedOperationException。
     * 目前只处理 attachment 同步用到的那一个常量。
     */
    private static void fixKnownFabricAccessors(String className) {
        String dotted = className.replace('/', '.');
        if ("net.fabricmc.fabric.mixin.object.builder.EntityDataSerializersAccessor"
                .equals(dotted)) {
            byte[] cur = MIXIN_PATCHES.get(className);
            if (cur == null) {
                return;
            }
            try {
                byte[] fixed = ClassFile.parse(cur).setObjectHookReturn(
                        "fabric_getDataHandlers",
                        "()Lnet/minecraft/util/CrudeIncrementalIntIdentityHashBiMap;",
                        "mcbridge/agent/Hook", "getEntityDataSerializers",
                        "()Ljava/lang/Object;",
                        "net/minecraft/util/CrudeIncrementalIntIdentityHashBiMap");
                if (fixed != null) {
                    MIXIN_PATCHES.put(className, fixed);
                    System.out.println("[loader] fabric accessor fixed: "
                            + className + "#fabric_getDataHandlers");
                }
            } catch (Throwable t) {
                PROBLEMS.add(className + ": entity data accessor fix failed " + t);
            }
            return;
        }
        if (!"net.fabricmc.fabric.mixin.attachment.ClientboundCustomPayloadPacketAccessor"
                .equals(dotted)) {
            return;
        }
        byte[] cur = MIXIN_PATCHES.get(className);
        if (cur == null) {
            return;
        }
        try {
            byte[] fixed = ClassFile.parse(cur).setIntReturn("getMaxPayloadSize", "()I", 1048576);
            if (fixed != null) {
                MIXIN_PATCHES.put(className, fixed);
                System.out.println("[loader] fabric accessor fixed: "
                        + className + "#getMaxPayloadSize()I = 1048576");
            }
        } catch (Throwable t) {
            PROBLEMS.add(className + ": fabric accessor fix failed " + t);
        }
    }

    private static void prepareMixinClass(String className, byte[] bytes) {
        if (MIXIN_PATCHES.containsKey(className)) {
            return;
        }
        try {
            ClassFile cf = ClassFile.parse(MIXIN_PATCHES.getOrDefault(className, bytes));
            boolean wasAbstract = cf.clearClassAbstract();
            MIXIN_PATCHES.put(className, cf.toBytes());
            if (className.endsWith("/LevelRendererMixin")) {
                try {
                    String dumpDir = System.getProperty("mcbridge.dumpDir");
                    if (dumpDir != null) {
                        java.nio.file.Files.write(java.nio.file.Path.of(
                                dumpDir, "patched-LevelRendererMixin.class"), cf.toBytes());
                    }
                } catch (Throwable ignored) {
                }
            }
            System.out.println("[loader] @Mixin " + className + " patched"
                    + (wasAbstract ? " (cleared class abstract)" : ""));
        } catch (Throwable t) {
            PROBLEMS.add(className + ": mixin class patch failed " + t);
        }
    }

    /**
     * @Shadow 方法必须在 mixin 类被加载前改写。这里只改字节、不加载类；
     * 真正 defineClass 发生在 MixinAwareLoader.findClass。
     */
    private static void prepareShadowMethods(String className, byte[] bytes,
                                             List<String[]> shadowMethods, List<String> targets) {
        if (shadowMethods == null || shadowMethods.isEmpty()) {
            return;
        }
        String staticTarget = targets == null || targets.isEmpty() ? null : targets.get(0);
        try {
            ClassFile cf = ClassFile.parse(bytes);
            int done = 0;
            for (String[] m : shadowMethods) {
                if (cf.rewriteShadowMethod(m[0], m[1], staticTarget)) {
                    done++;
                } else {
                    PROBLEMS.add(className + ": @Shadow 方法 " + m[0] + m[1]
                            + " 不存在，或 static 方法没有可转发目标类，未改写");
                }
            }
            if (done > 0) {
                boolean wasAbstract = cf.clearClassAbstract();
                MIXIN_PATCHES.put(className, cf.toBytes());
                System.out.println("[loader] @Mixin " + className + " rewrote " + done
                        + " @Shadow method(s)" + (wasAbstract ? " (cleared class abstract)" : ""));
                if (targets != null && targets.size() > 1) {
                    System.out.println("[loader] @Mixin " + className + " has " + targets.size()
                            + " targets; static @Shadow methods forward to " + staticTarget);
                }
            }
        } catch (Throwable t) {
            PROBLEMS.add(className + ": @Shadow 改写失败 " + t);
        }
    }

    /**
     * @Invoker 接口方法：必须在接口加载前补成 default 方法，否则目标类 cast 到
     * 接口后调用会 AbstractMethodError。
     */
    private static void prepareInvokerMethods(String className, byte[] bytes,
                                               List<ClassAnnotations.Invoker> invokers,
                                               List<String> targets) {
        if (invokers == null || invokers.isEmpty()) {
            return;
        }
        String target = targets == null || targets.isEmpty() ? null : targets.get(0);
        try {
            ClassFile cf = ClassFile.parse(MIXIN_PATCHES.getOrDefault(className, bytes));
            int done = 0;
            for (ClassAnnotations.Invoker invoker : invokers) {
                if (cf.rewriteInvoker(target, invoker.method, invoker.methodDesc, invoker.target)) {
                    done++;
                } else {
                    PROBLEMS.add(className + ": @Invoker " + invoker.method + " 无法改写");
                }
            }
            if (done > 0) {
                MIXIN_PATCHES.put(className, cf.toBytes());
                System.out.println("[loader] @Mixin " + className + " rewrote " + done
                        + " @Invoker method(s) -> " + target);
            }
        } catch (Throwable t) {
            PROBLEMS.add(className + ": @Invoker 改写失败 " + t);
        }
    }

    /**
     * @Accessor 静态 getter：必须在 mixin 接口被加载前改写。
     * 先读 MIXIN_PATCHES，避免覆盖同一类上已经做过的 @Shadow 改写。
     */
    private static void prepareAccessorMethods(String className, byte[] original,
                                               List<ClassAnnotations.Accessor> accessors,
                                               List<String> targets) {
        if (accessors == null || accessors.isEmpty() || targets == null || targets.isEmpty()) {
            return;
        }
        String target = targets.get(0);
        try {
            byte[] base = MIXIN_PATCHES.getOrDefault(className, original);
            ClassFile cf = ClassFile.parse(base);
            int done = 0;
            for (ClassAnnotations.Accessor a : accessors) {
                if (cf.rewriteAccessor(target, a.method, a.methodDesc, a.field)) {
                    done++;
                } else {
                    PROBLEMS.add(className + ": @Accessor " + a.method + a.methodDesc
                            + "（字段 " + a.field + "）改写失败");
                }
            }
            if (done > 0) {
                MIXIN_PATCHES.put(className, cf.toBytes());
                System.out.println("[loader] @Mixin " + className + " rewrote " + done
                        + " @Accessor method(s) -> " + target.replace('/', '.'));
            }
        } catch (Throwable t) {
            PROBLEMS.add(className + ": @Accessor 改写失败 " + t);
        }
    }

    private static void registerOneRealInject(String id, URLClassLoader loader, String mixinClass,
                                              String target, ClassAnnotations.Inject inject,
                                              List<String[]> shadowFields,
                                              List<String[]> shadowMethods) {
        if (mixinClass.endsWith("ParticleResourcesMixin")
                && "onRegisterDefaultFactories".equals(inject.handler)) {
            String marker = "agent:fabric-particles-init";
            SPECS.computeIfAbsent(target, k -> new ArrayList<>()).add(new String[]{
                    "registerProviders", "()V", marker, "RETURN", "1"
            });
            TARGET_HOOKS.put(marker, Hook::initFabricParticleProviders);
            System.out.println("[loader] @Mixin ParticleResources#registerProviders -> "
                    + "Hook.initFabricParticleProviders (direct target call)");
            return;
        }
        String at = inject.at == null ? "HEAD" : inject.at.toUpperCase();
        String method = inject.method;
        String desc;
        String name;
        int paren = method.indexOf('(');
        if (paren >= 0) {
            name = method.substring(0, paren);
            desc = method.substring(paren);
        } else {
            name = method;
            desc = findMethodDesc(target, method);
        }
        if (desc == null) {
            PROBLEMS.add(id + ": cannot resolve " + target + "#" + method);
            return;
        }

        // 处理方法的签名解析：先剥掉末尾的 CallbackInfo / CallbackInfoReturnable，
        // 再剥掉可选的目标对象参数，剩下的必须正好等于目标方法的参数表。
        // 这样既支持旧的无参 / 单 CallbackInfo / 单目标对象，也支持
        // (Target, args..., CallbackInfo) 和 (args..., CallbackInfo)。
        String handlerParams = inject.handlerDesc.substring(1, inject.handlerDesc.indexOf(')'));
        List<String> handlerTypes = new ArrayList<>(descriptorTypes(handlerParams));
        boolean withInfo = !handlerTypes.isEmpty()
                && "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;"
                        .equals(handlerTypes.get(handlerTypes.size() - 1));
        boolean returnable = !handlerTypes.isEmpty()
                && "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;"
                        .equals(handlerTypes.get(handlerTypes.size() - 1));
        if (withInfo || returnable) {
            handlerTypes.remove(handlerTypes.size() - 1);
        }
        boolean handlerHasTarget = !handlerTypes.isEmpty()
                && ("L" + target + ";").equals(handlerTypes.get(0));
        if (handlerHasTarget) {
            handlerTypes.remove(0);
        }
        List<String> targetTypes = descriptorTypes(
                desc.substring(1, desc.indexOf(')')));
        boolean argsMode = withInfo && !handlerTypes.isEmpty()
                && handlerTypes.equals(targetTypes);
        // 构造器的 RETURN/TAIL：处理方法签名里带构造器参数 + CallbackInfo，
        // 但 RETURN/TAIL 桥目前只传 this（没有逐参数装箱的变长前缀）。
        // 允许注册，调用时把缺失的构造器参数补零值；像 Sodium 的 init 这种
        // 只用 this 的构造器钩子就能正常跑，参数真被用到时日志会暴露局限。
        boolean constructorReturnArgs = argsMode && "<init>".equals(name)
                && ("RETURN".equals(at) || "TAIL".equals(at));
        boolean singleTarget = handlerHasTarget && handlerTypes.isEmpty()
                && !withInfo && !returnable;
        if (!handlerTypes.isEmpty() && !argsMode) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: handler signature " + inject.handlerDesc
                    + " (参数表与目标方法不匹配；参数 + CallbackInfo 只支持 HEAD)");
            return;
        }
        if (argsMode && !"HEAD".equals(at) && !constructorReturnArgs) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: 方法参数 + CallbackInfo 只支持 HEAD（" + at + "）");
            return;
        }
        if (returnable && !handlerTypes.isEmpty()) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: CallbackInfoReturnable 暂不支持方法参数捕获");
            return;
        }
        if (returnable && desc.endsWith(")V")) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: CallbackInfoReturnable 不能用于 void 方法");
            return;
        }

        String[] invokeRef = null;
        String[] fieldRef = null;
        // @At("RETURN") 的真语义是"每条 return 指令前"。现在注入器支持
        // 多插点，所以不再需要"只有一条 return 才做"的退让 —— 数出条数
        // 只是为了日志，0 条才拒绝。
        if ("RETURN".equals(at)) {
            int returns = returnCountOf(target, name, desc);
            if (returns <= 0) {
                System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                        + " skipped: @At(RETURN) " + target.replace('/', '.') + "#" + name
                        + " has no return instruction");
                return;
            }
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " @At(RETURN) covers " + returns + " return(s)");
        } else if ("INVOKE".equals(at)) {
            invokeRef = ClassAnnotations.parseInvokeTarget(inject.target);
            if (invokeRef == null) {
                System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                        + " skipped: @At(INVOKE) 缺少可解析的 target（" + inject.target + "）");
                return;
            }
        } else if ("FIELD".equals(at)) {
            fieldRef = ClassAnnotations.parseFieldTarget(inject.target);
            if (fieldRef == null) {
                System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                        + " skipped: @At(FIELD) 缺少可解析的 target（" + inject.target + "）");
                return;
            }
        } else if (!"HEAD".equals(at) && !"TAIL".equals(at)) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: @At(" + inject.at + ") 只支持 HEAD/TAIL/RETURN/INVOKE/FIELD");
            return;
        }

        int flags = methodFlagsOf(target, name, desc);
        boolean isStatic = flags >= 0 && (flags & 0x0008) != 0;
        // CallbackInfo 只有 HEAD 注入点能真正取消：那里还没有执行原方法体，
        // 前缀里的 ifeq 可以直接跳到"返回零值"。TAIL/RETURN/INVOKE 仍只打警告。
        boolean cancelable = (withInfo || returnable) && "HEAD".equals(at);
        if (returnable && !"HEAD".equals(at)) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: CallbackInfoReturnable 只支持 HEAD（" + at + "）");
            return;
        }
        boolean hasShadows = shadowFields != null && !shadowFields.isEmpty();
        boolean hasShadowMethods = shadowMethods != null && !shadowMethods.isEmpty();
        if ((hasShadows || hasShadowMethods) && isStatic) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: 目标 " + target.replace('/', '.') + "#" + name
                    + " 是静态方法，@Shadow 拿不到实例");
            return;
        }
        if (handlerHasTarget && isStatic) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " skipped: 处理方法要求目标对象，但 " + target.replace('/', '.') + "#"
                    + name + " 是静态方法");
            return;
        }
        // 需要同步 @Shadow 字段/方法转发、或处理方法签名要目标对象时，把 this 传进去。
        boolean passThis = (hasShadows || hasShadowMethods || handlerHasTarget) && !isStatic;

        String marker = "mixin:" + id + ":" + mixinClass + "#" + inject.handler + "@" + at + ":" + name
                + (invokeRef == null ? "" : "->" + invokeRef[1])
                + (fieldRef == null ? "" : "->" + fieldRef[1] + ":" + fieldRef[2]);
        if (inject.ordinal >= 0) {
            System.out.println("[loader] @Mixin " + mixinClass + "#" + inject.handler
                    + " @At(" + at + ") ordinal=" + inject.ordinal);
        }
        String refOwner = invokeRef != null ? invokeRef[0] : fieldRef != null ? fieldRef[0] : null;
        String refName = invokeRef != null ? invokeRef[1] : fieldRef != null ? fieldRef[1] : null;
        String refDesc = invokeRef != null ? invokeRef[2] : fieldRef != null ? fieldRef[2] : null;
        String[] spec = new String[]{name, desc, marker, at, passThis ? "1" : "0",
                refOwner, refName, refDesc, String.valueOf(inject.ordinal),
                cancelable ? "1" : "0", returnable ? "1" : "0",
                handlerHasTarget ? "1" : "0", argsMode ? "1" : "0"};
        SPECS.computeIfAbsent(target, k -> new ArrayList<>()).add(spec);
        RealMixinHook hook = new RealMixinHook(loader, mixinClass, inject.handler,
                inject.handlerDesc, withInfo, returnable, argsMode, handlerHasTarget,
                shadowFields == null ? List.of() : shadowFields,
                hasShadowMethods, cancelable);
        HOOKS.put(marker, hook);
        if (passThis) {
            TARGET_HOOKS.put(marker, hook);
        }
        System.out.println("[loader] @Mixin " + at + " " + target.replace('/', '.')
                + "#" + name + desc
                + (invokeRef == null ? "" : " before " + invokeRef[0].replace('/', '.')
                        + "." + invokeRef[1] + invokeRef[2])
                + (fieldRef == null ? "" : " on field " + fieldRef[0].replace('/', '.')
                        + "." + fieldRef[1] + ":" + fieldRef[2])
                + " -> " + mixinClass + "#" + inject.handler
                + (returnable ? " (CallbackInfoReturnable 桩)"
                        : withInfo && argsMode ? " (方法参数 + CallbackInfo)"
                        : withInfo ? " (CallbackInfo 桩)"
                        : singleTarget ? " (带目标对象参数)" : "")
                + (passThis ? " (带 this，Shadow 字段 " + (shadowFields == null ? 0 : shadowFields.size()) + " 个 / 方法 " + (shadowMethods == null ? 0 : shadowMethods.size()) + " 个)" : ""));
    }

    /**
     * @Redirect：把目标方法里的一条 invoke 换成"同类静态桥 -> Hook.redirectXxx(marker) ->
     * mixin 的处理方法"。只支持无参调用（receiver 之外没有参数），其余明确拒绝。
     */
    private static void registerOneRedirect(String id, URLClassLoader loader, String mixinClass,
                                            String target, ClassAnnotations.Redirect r) {
        String method = r.method;
        String name;
        String desc;
        int paren = method.indexOf('(');
        if (paren >= 0) {
            name = method.substring(0, paren);
            desc = method.substring(paren);
        } else {
            name = method;
            desc = findMethodDesc(target, method);
        }
        if (desc == null) {
            PROBLEMS.add(id + ": cannot resolve @Redirect method " + target + "#" + method);
            return;
        }
        if ("removeOldMapAlloc".equals(r.handler)) {
            // Lithium 的这条 @Redirect 故意返回 null，真正替换值靠同一 mixin 里的
            // @ModifyVariable(useFasterCollection)。当前 @ModifyVariable 还没实现，
            // 只做前半段会把 CompoundTag.values 变成 null，导致所有区块读取 NPE。
            PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                    + " skipped (paired @ModifyVariable unsupported)");
            System.out.println("[loader] mixin @Redirect skipped (paired @ModifyVariable): "
                    + target.replace('/', '.') + "#" + name + " -> " + r.handler);
            return;
        }
        if (r.handler.startsWith("initializeNeighbors") || r.handler.startsWith("skipSetNeighbors")) {
            // FerriteCore 把 StateHolder.initializeNeighbors 换成 handler，handler 里
            // 依赖 StateHolderAccess 接口已经合入目标类。加载器还没做 accessor 接口
            // 直连字段，这里先退回原版初始化，避免 neighbors 为 null 后整块注册崩掉。
            PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                    + " skipped (accessor interface not merged)");
            System.out.println("[loader] mixin @Redirect skipped (accessor interface): "
                    + target.replace('/', '.') + "#" + name + " -> " + r.handler);
            return;
        }
        if (mixinClass.equals("net.caffeinemc.mods.lithium.mixin.alloc.entity_iteration.EntitySectionMixin")
                && r.handler.equals("directIterator")) {
            // 这条 @Redirect 把 ClassInstanceMultiMap.iterator() 换成直接遍历数组，
            // 依赖 accessor 接口直接读字段；桥接失败时返回 null，PlayerSpawnFinder
            // 拿到的 collidingEntities 就是 null。先退回原版迭代器。
            PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                    + " skipped (direct iterator bridge)");
            System.out.println("[loader] mixin @Redirect skipped (direct iterator): "
                    + target.replace('/', '.') + "#" + name + " -> " + r.handler);
            return;
        }
        if (mixinClass.equals("net.caffeinemc.mods.lithium.mixin.minimal_nonvanilla.spawning.NaturalSpawnerMixin")
                && r.handler.equals("iterateEntitiesChunkAware")) {
            // handler 需要 ServerLevelAccessor 接口已经合入 ServerLevel；当前
            // interface bridge 没合入，强转直接 ClassCastException，返回 null 后
            // NaturalSpawner 遍历 entities 会 NPE。先退回原版遍历。
            PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                    + " skipped (accessor interface not merged)");
            System.out.println("[loader] mixin @Redirect skipped (spawner accessor): "
                    + target.replace('/', '.') + "#" + name + " -> " + r.handler);
            return;
        }
        try {
            Class<?> mixinType = loader.loadClass(mixinClass);
            if (mixinType.isInterface()) {
                // interface mixin 的 private handler 是“合并进目标类的私有方法”，
                // 不能像普通 mixin 那样 new 一个实例再反射调用；桥里拿不到
                // 目标实例时直接退回原调用，避免返回 null。
                PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                        + " skipped (interface mixin)");
                System.out.println("[loader] mixin @Redirect skipped (interface mixin): "
                        + target.replace('/', '.') + "#" + name + " -> " + r.handler);
                return;
            }
            try {
                mixinType.getDeclaredConstructor();
            } catch (NoSuchMethodException noCtor) {
                // abstract mixin / 只有带参构造器的类无法被懒加载实例化，
                // 运行期会落进 catch 并给基本类型返回 null，直接退回原调用。
                PROBLEMS.add(id + ": @Redirect " + target + "#" + name
                        + " skipped (mixin has no no-arg constructor)");
                System.out.println("[loader] mixin @Redirect skipped (no no-arg constructor): "
                        + target.replace('/', '.') + "#" + name + " -> " + r.handler);
                return;
            }
        } catch (Throwable ignored) {
        }
        // 处理方法收 receiver + 原参数，返回值和被替掉的那条调用一致。
        String marker = "mixin:" + id + ":" + mixinClass + "#" + r.handler
                + "@REDIRECT:" + r.targetName;

        if ("FIELD".equals(r.at)) {
            boolean write = r.handlerDesc.endsWith(")V");
            // 字段 redirect 的桥按“receiver（+ 写入值）”构造；处理方法最多再带
            // 对应参数。读最多 1 个（owner），写最多 2 个（owner + value）。
            // 超过这个数量当前桥无法匹配，继续明确跳过而不是运行期返回默认值。
            int maxHandlerArgs = write ? 2 : 1;
            if (argCountOf(r.handlerDesc) > maxHandlerArgs) {
                // 字段 redirect 的 handler 在真 Mixin 里收“字段值 + 原方法参数”；
                // 本加载器的桥目前只传 receiver，handler 参数一多就找不到方法，
                // 返回 null 会把 getfield 的数组/对象变成 null。先退回原字段访问。
                PROBLEMS.add(id + ": @Redirect(FIELD) " + target + "#" + name
                        + " skipped (handler args unsupported)");
                System.out.println("[loader] mixin @Redirect(FIELD) skipped (handler args): "
                        + target.replace('/', '.') + "#" + name + " -> " + r.handler);
                return;
            }
            String fieldBridgeDesc = write
                    ? "(L" + r.targetOwner + ";" + r.targetDesc + ")V"
                    : "(L" + r.targetOwner + ";)" + r.targetDesc;
            MixinRedirectHook hook = new MixinRedirectHook(loader, mixinClass,
                    r.handler, r.handlerDesc, write ? 1 : 0);
            FIELDREDIRECTS.computeIfAbsent(target, k -> new ArrayList<>())
                    .add(new String[]{name, desc, marker, r.targetOwner, r.targetName,
                            r.targetDesc, fieldBridgeDesc, write ? "put" : "get"});
            REDIRECT_HOOKS.put(marker, hook);
            System.out.println("[loader] @Mixin @Redirect(FIELD) " + target.replace('/', '.')
                    + "#" + name + desc + " 里的 " + r.targetOwner.replace('/', '.') + "."
                    + r.targetName + ":" + r.targetDesc + " (" + (write ? "write" : "read")
                    + ") -> " + mixinClass + "#" + r.handler);
            return;
        }

        String bridgeDesc = "(L" + r.targetOwner + ";" + r.targetDesc.substring(1);
        MixinRedirectHook hook = new MixinRedirectHook(loader, mixinClass,
                r.handler, r.handlerDesc, argCountOf(r.targetDesc));
        REDIRECTS.computeIfAbsent(target, k -> new ArrayList<>())
                .add(new String[]{name, desc, marker, r.targetOwner, r.targetName,
                        r.targetDesc, bridgeDesc});
        REDIRECT_HOOKS.put(marker, hook);
        System.out.println("[loader] @Mixin @Redirect " + target.replace('/', '.') + "#" + name
                + desc + " 里的 " + r.targetOwner.replace('/', '.') + "." + r.targetName
                + r.targetDesc + " -> " + mixinClass + "#" + r.handler
                + " (args " + argCountOf(r.targetDesc) + ")");
    }

    /** @ModifyArg：桥把 args[index] 换掉后，再调用原方法。 */
    private static void registerOneModifyArg(String id, URLClassLoader loader, String mixinClass,
                                             String target, ClassAnnotations.ModifyArg m) {
        String method = m.method;
        String name;
        String desc;
        int paren = method.indexOf('(');
        if (paren >= 0) {
            name = method.substring(0, paren);
            desc = method.substring(paren);
        } else {
            name = method;
            desc = findMethodDesc(target, method);
        }
        if (desc == null) {
            PROBLEMS.add(id + ": cannot resolve @ModifyArg method " + target + "#" + method);
            return;
        }
        if ("<init>".equals(name)) {
            // 构造器里 this 还是 uninitializedThis，字节码层面不能在 invokespecial
            // 之前拿它当接收者调 mixin 实例方法，否则 VerifyError。
            PROBLEMS.add(id + ": @ModifyArg on constructor skipped " + target + "#" + name);
            System.out.println("[loader] mixin @ModifyArg on constructor skipped: "
                    + target.replace('/', '.') + "#" + name + " -> " + m.handler);
            return;
        }
        String marker = "mixin:" + id + ":" + mixinClass + "#" + m.handler
                + "@MODIFYARG:" + m.targetName + "#" + m.index;
        MODIFYARGS.computeIfAbsent(target, k -> new ArrayList<>())
                .add(new String[]{name, desc, marker, m.targetOwner, m.targetName,
                        m.targetDesc, String.valueOf(m.index), mixinClass, m.handler});
        MODIFYARG_HOOKS.put(marker, new MixinModifyArgHook(loader, mixinClass, m.handler));
        System.out.println("[loader] @Mixin @ModifyArg " + target.replace('/', '.') + "#" + name
                + desc + " 里的 " + m.targetOwner.replace('/', '.') + "." + m.targetName
                + m.targetDesc + " index=" + m.index + " -> " + mixinClass + "#" + m.handler);
    }

    /** 描述符里的参数个数（数组算一个）。 */
    private static int argCountOf(String descriptor) {
        int count = 0;
        int i = 1;                                   // 跳过 '('
        while (i < descriptor.length() && descriptor.charAt(i) != ')') {
            while (descriptor.charAt(i) == '[') {
                i++;
            }
            if (descriptor.charAt(i) == 'L') {
                i = descriptor.indexOf(';', i) + 1;
            } else {
                i++;
            }
            count++;
        }
        return count;
    }

    /** 参数类型描述符对应的零值；对象/数组为 null。 */
    private static Object zeroOf(String desc) {
        return switch (desc.charAt(0)) {
            case 'Z' -> Boolean.FALSE;
            case 'B' -> (byte) 0;
            case 'C' -> (char) 0;
            case 'S' -> (short) 0;
            case 'I' -> 0;
            case 'J' -> 0L;
            case 'F' -> 0F;
            case 'D' -> 0D;
            default -> null;
        };
    }

    /** @Redirect 的处理动作：懒加载 mixin 实例，调用处理方法并把 receiver 传进去。 */
    private static final class MixinRedirectHook implements RedirectHook {
        private final URLClassLoader loader;
        private final String mixinClass;
        private final String handlerName;
        private final String handlerDesc;
        private final int argCount;
        private Object instance;
        private Method handler;

        MixinRedirectHook(URLClassLoader loader, String mixinClass,
                          String handlerName, String handlerDesc, int argCount) {
            this.loader = loader;
            this.mixinClass = mixinClass;
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.argCount = argCount;
        }

        @Override
        public Object apply(Object receiver, Object[] args) {
            return invoke(receiver, args, 1);
        }

        @Override
        public Object applyStatic(Object[] args) {
            return invoke(null, args, 0);
        }

        private Object invoke(Object receiver, Object[] args, int receiverSlots) {
            try {
                if (handler == null) {
                    Class<?> c = loader.loadClass(mixinClass);
                    java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    String instanceKey = System.identityHashCode(loader) + ":" + mixinClass;
                    synchronized (MIXIN_INSTANCES) {
                        instance = MIXIN_INSTANCES.get(instanceKey);
                        if (instance == null) {
                            instance = ctor.newInstance();
                            MIXIN_INSTANCES.put(instanceKey, instance);
                        }
                    }
                    Method[] all = c.getDeclaredMethods();
                    for (Method m : all) {
                        if (m.getName().equals(handlerName)
                                && m.getParameterCount() == receiverSlots + argCount) {
                            handler = m;
                            break;
                        }
                    }
                    if (handler == null) {
                        throw new NoSuchMethodException(handlerName + "(" + handlerDesc + ")");
                    }
                    handler.setAccessible(true);
                }
                Object[] call = new Object[receiverSlots + argCount];
                if (receiverSlots == 1) {
                    call[0] = receiver;
                }
                if (argCount > 0) {
                    System.arraycopy(args, 0, call, receiverSlots, argCount);
                }
                return handler.invoke(instance, call);
            } catch (Throwable t) {
                Throwable cause = t.getCause() == null ? t : t.getCause();
                warnOnce("@Redirect:" + mixinClass + "#" + handlerName,
                        "[loader] @Mixin @Redirect " + mixinClass + "#" + handlerName
                                + " threw: " + cause);
                // 不能把 null 交给基本类型桥：调用点的 unbox 会直接 NPE/VerifyError。
                // 这里按 handler 的返回类型给默认值，让日志里的错误成为唯一症状，
                // 而不是整帧崩掉。
                int close = handlerDesc.indexOf(')');
                if (close >= 0 && close + 1 < handlerDesc.length()) {
                    return zeroOf(handlerDesc.substring(close + 1));
                }
                if (handler != null) {
                    Class<?> rt = handler.getReturnType();
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == float.class) return 0F;
                    if (rt == double.class) return 0D;
                    if (rt == boolean.class) return false;
                    if (rt == byte.class) return (byte) 0;
                    if (rt == short.class) return (short) 0;
                    if (rt == char.class) return (char) 0;
                }
                return null;
            }
        }
    }

    /** @ModifyArg 的处理动作：只把一个参数交给处理方法，返回值替换它。 */
    private static final class MixinModifyArgHook implements RedirectHook {
        private final URLClassLoader loader;
        private final String mixinClass;
        private final String handlerName;
        private Object instance;
        private Method handler;

        MixinModifyArgHook(URLClassLoader loader, String mixinClass, String handlerName) {
            this.loader = loader;
            this.mixinClass = mixinClass;
            this.handlerName = handlerName;
        }

        @Override
        public Object apply(Object receiver, Object[] args) {
            return args.length > 0 ? args[0] : null;
        }

        @Override
        public Object applyArg(Object[] args, int index) {
            try {
                if (handler == null) {
                    Class<?> c = loader.loadClass(mixinClass);
                    java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    String instanceKey = System.identityHashCode(loader) + ":" + mixinClass;
                    synchronized (MIXIN_INSTANCES) {
                        instance = MIXIN_INSTANCES.get(instanceKey);
                        if (instance == null) {
                            instance = ctor.newInstance();
                            MIXIN_INSTANCES.put(instanceKey, instance);
                        }
                    }
                    for (Method m : c.getDeclaredMethods()) {
                        if (m.getName().equals(handlerName) && m.getParameterCount() == 1) {
                            handler = m;
                            break;
                        }
                    }
                    if (handler == null) {
                        throw new NoSuchMethodException(handlerName + "(?)");
                    }
                    handler.setAccessible(true);
                }
                if (index < 0 || index >= args.length) {
                    return null;
                }
                return handler.invoke(instance, args[index]);
            } catch (Throwable t) {
                Throwable cause = t.getCause() == null ? t : t.getCause();
                warnOnce("@ModifyArg:" + mixinClass + "#" + handlerName,
                        "[loader] @Mixin @ModifyArg " + mixinClass + "#" + handlerName
                                + " threw: " + cause);
                return index >= 0 && index < args.length ? args[index] : null;
            }
        }
    }

    /**
     * 模组类加载器：普通类照旧从 jar 读；@Shadow 方法被改写过的 mixin 类
     * 从 MIXIN_PATCHES 里 defineClass。不能在父加载器里定义 —— 那里的字节还是
     * abstract 原版，实例化会直接 AbstractMethodError。
     */
    private static final class MixinAwareLoader extends URLClassLoader {
        MixinAwareLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            // 统一走父加载器：所有模组 jar 已经 append 到 system classpath，
            // Minecraft 目标类和模组类共享同一份接口/类，避免 loader constraint。
            // mixin 类的改写由 Agent 的 transformer 在网络加载时替换字节。
            Class<?> patchedLoaded = findLoadedClass(name);
            if (patchedLoaded != null) {
                if (resolve) {
                    resolveClass(patchedLoaded);
                }
                return patchedLoaded;
            }
            try {
                return super.loadClass(name, resolve);
            } catch (ClassNotFoundException e) {
                byte[] patched = MIXIN_PATCHES.get(name);
                if (patched != null) {
                    Class<?> c = defineClass(name, patched, 0, patched.length);
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                throw e;
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] patched = MIXIN_PATCHES.get(name);
            if (patched != null) {
                return defineClass(name, patched, 0, patched.length);
            }
            return super.findClass(name);
        }
    }

    /** 处理类按需实例化：扫描阶段绝不加载模组类，否则会把目标类提前定义掉。 */
    private static final class RealMixinHook
            implements Runnable, java.util.function.Consumer<Object> {
        private final URLClassLoader loader;
        private final String mixinClass;
        private final String handlerName;
        private final String handlerDesc;
        private final boolean withInfo;
        private final boolean returnable;
        private final boolean argsMode;
        private final boolean handlerHasTarget;
        private final List<String> handlerArgTypes;
        private final List<String[]> shadowFields;
        private final boolean hasShadowMethods;
        private final boolean cancelable;
        private volatile boolean disabled;
        private Object instance;
        private Method handler;
        private int handlerParamCount;
        private java.lang.reflect.Constructor<?> infoCtor;
        private Method isCancelled;
        private Method getReturnValue;

        RealMixinHook(URLClassLoader loader, String mixinClass, String handlerName,
                      String handlerDesc, boolean withInfo, boolean returnable,
                      boolean argsMode, boolean handlerHasTarget,
                      List<String[]> shadowFields, boolean hasShadowMethods, boolean cancelable) {
            this.loader = loader;
            this.mixinClass = mixinClass;
            this.handlerName = handlerName;
            this.handlerDesc = handlerDesc;
            this.withInfo = withInfo;
            this.returnable = returnable;
            this.argsMode = argsMode;
            this.handlerHasTarget = handlerHasTarget;
            String handlerParams = handlerDesc.substring(1, handlerDesc.indexOf(')'));
            List<String> types = new ArrayList<>(descriptorTypes(handlerParams));
            if (handlerHasTarget && !types.isEmpty()) {
                types.remove(0);
            }
            if ((withInfo || returnable) && !types.isEmpty()) {
                types.remove(types.size() - 1);
            }
            this.handlerArgTypes = types;
            this.shadowFields = shadowFields;
            this.hasShadowMethods = hasShadowMethods;
            this.cancelable = cancelable;
        }

        @Override
        public void run() {
            accept(null);
        }

        /**
         * @Shadow 的语义是"这个字段其实是目标类的字段"。
         * 我们没有把处理类合并进目标类，所以用"进来时抄一遍、出去时写回"来近似：
         * 处理代码里 this.field 读写的是自己身上那份副本，边界处与目标实例对齐。
         * 局限：处理方法的生命周期跨不过这次调用（长期持有的状态不会自动跟着目标变）。
         */
        @Override
        public void accept(Object target) {
            if (disabled) {
                return;
            }
            Object previous = Hook.swapShadowTarget(target);
            try {
                if (handler == null) {
                    Class<?> c = loader.loadClass(mixinClass);
                    java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    String instanceKey = System.identityHashCode(loader) + ":" + mixinClass;
                    synchronized (MIXIN_INSTANCES) {
                        instance = MIXIN_INSTANCES.get(instanceKey);
                        if (instance == null) {
                            instance = ctor.newInstance();
                            MIXIN_INSTANCES.put(instanceKey, instance);
                        }
                    }
                    Class<?>[] types = handlerTypes(handlerDesc);
                    handlerParamCount = types.length;
                    // 带参数的处理方法必须按 (名字, 参数类型) 查 —— 只给名字会
                    // NoSuchMethodException，然后被当成"处理代码没跑"。
                    handler = c.getDeclaredMethod(handlerName, types);
                    if (withInfo || returnable) {
                        String infoName = returnable
                                ? "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
                                : "org.spongepowered.asm.mixin.injection.callback.CallbackInfo";
                        Class<?> info = loader.loadClass(infoName);
                        infoCtor = info.getDeclaredConstructor();
                        infoCtor.setAccessible(true);
                        isCancelled = info.getMethod("isCancelled");
                        if (returnable) {
                            getReturnValue = info.getMethod("getReturnValue");
                        }
                    }
                    handler.setAccessible(true);
                }
                boolean synced = syncShadowFields(target, true);
                Object info = null;
                if (withInfo || returnable) {
                    info = Hook.takeInfoOverride();
                    if (info == null) {
                        info = infoCtor.newInstance();
                    }
                }
                Object[] args = argsMode ? Hook.takeArgsOverride() : null;
                Object[] call = new Object[handlerParamCount];
                int k = 0;
                if (handlerHasTarget) {
                    call[k++] = target;
                }
                if (argsMode) {
                    // HEAD 有真实参数；构造器 RETURN/TAIL 的变长参数前缀还没做，
                    // 这里按处理方法声明的类型补零值，至少让只用 this 的钩子跑起来。
                    for (int i = 0; i < handlerArgTypes.size(); i++) {
                        Object value = args != null && i < args.length ? args[i] : null;
                        if (value == null) {
                            value = zeroOf(handlerArgTypes.get(i));
                        }
                        call[k++] = value;
                    }
                }
                if (info != null) {
                    call[k++] = info;
                }
                if (k != handlerParamCount) {
                    throw new IllegalArgumentException("handler 参数个数不匹配: " + handlerDesc
                            + " 需要 " + handlerParamCount + "，实际装 " + k);
                }
                try {
                    handler.invoke(instance, call);
                } catch (Throwable handlerFailure) {
                    Throwable cause = handlerFailure.getCause() == null
                            ? handlerFailure : handlerFailure.getCause();
                    // handler 在自己的 mixin 实例上执行；如果它直接调用 this 上的
                    // 目标类方法，会 cast mixin 实例 -> 目标类失败。这样的钩子
                    // 本加载器还无法等价执行，失败一次后就停用，避免每 tick 刷异常。
                    if (cause instanceof ClassCastException
                            && String.valueOf(cause.getMessage()).contains("mixin.")) {
                        if (!disabled) {
                            disabled = true;
                            System.out.println("[loader] @Mixin " + mixinClass + "#" + handlerName
                                    + " disabled: handler uses `this` on the target type, which this"
                                    + " loader cannot forward yet");
                        }
                        return;
                    }
                    if ("sodium$replace".equals(handlerName)) {
                        System.out.println("[dbg] sodium$replace handler threw: " + handlerFailure);
                        handlerFailure.printStackTrace(System.out);
                    }
                    throw handlerFailure;
                }
                if ("sodium$replace".equals(handlerName)) {
                    try {
                        if (debugField(target, "viewArea").equals("null")) {
                            Hook.fixSodiumViewArea(target);
                        }
                    } catch (Throwable ignored) {
                    }
                    System.out.println("[dbg] replace target=" + target.getClass().getName()
                            + " instance=" + instance.getClass().getName()
                            + " handler=" + handler.getDeclaringClass().getName()
                            + " mixinRenderer=" + debugField(instance, "renderer")
                            + " mixinViewArea=" + debugField(instance, "viewArea")
                            + " mixinDispatcher=" + debugField(instance, "sectionRenderDispatcher")
                            + " targetDispatcher=" + debugField(target, "sectionRenderDispatcher"));
                    try {
                        byte[] runtimeBytes = ModLoader.mixinPatch(instance.getClass().getName());
                        if (runtimeBytes != null) {
                            String dumpDir = System.getProperty("mcbridge.dumpDir");
                            if (dumpDir != null) {
                                java.nio.file.Files.write(java.nio.file.Path.of(
                                        dumpDir, "runtime-LevelRendererMixin.class"), runtimeBytes);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (info != null && Boolean.TRUE.equals(isCancelled.invoke(info))) {
                    String cancelKey = mixinClass + "#" + handlerName;
                    boolean firstCancelLog = CANCEL_LOGGED.add(cancelKey);
                    if (cancelable) {
                        if (returnable) {
                            Object value = getReturnValue.invoke(info);
                            if (value != null) {
                                Hook.setReturnValue(value);
                            }
                            if (firstCancelLog) {
                                System.out.println("[loader] @Mixin " + mixinClass + "#" + handlerName
                                        + " cancel() accepted —— HEAD bridge will return "
                                        + (value == null ? "the type default" : value));
                            }
                        } else {
                            if (firstCancelLog) {
                                System.out.println("[loader] @Mixin " + mixinClass + "#" + handlerName
                                        + " cancel() accepted —— HEAD bridge will skip the original method");
                            }
                        }
                    } else if (firstCancelLog) {
                        System.out.println("[loader] @Mixin " + mixinClass + "#" + handlerName
                                + " called cancel() —— 本加载器无法跳过原方法，已忽略（不是静默成功）");
                    }
                } else if (returnable && getReturnValue.invoke(info) != null) {
                    System.out.println("[loader] @Mixin " + mixinClass + "#" + handlerName
                            + " setReturnValue() without cancel() —— 原方法没有被取消，返回值不生效");
                }
                if (synced) {
                    syncShadowFields(target, false);
                }
            } catch (Throwable t) {
                Throwable cause = t.getCause() == null ? t : t.getCause();
                warnOnce("@Mixin:" + mixinClass + "#" + handlerName,
                        "[loader] @Mixin " + mixinClass + "#" + handlerName
                                + " threw: " + cause);
            } finally {
                Hook.restoreShadowTarget(previous);
            }
        }

        private Class<?>[] handlerTypes(String desc) throws ClassNotFoundException {
            List<String> types = descriptorTypes(desc.substring(1, desc.indexOf(')')));
            Class<?>[] out = new Class<?>[types.size()];
            for (int i = 0; i < out.length; i++) {
                String t = types.get(i);
                char c = t.charAt(0);
                out[i] = switch (c) {
                    case 'Z' -> boolean.class;
                    case 'B' -> byte.class;
                    case 'C' -> char.class;
                    case 'S' -> short.class;
                    case 'I' -> int.class;
                    case 'J' -> long.class;
                    case 'F' -> float.class;
                    case 'D' -> double.class;
                    case 'L' -> loader.loadClass(
                            t.substring(1, t.length() - 1).replace('/', '.'));
                    case '[' -> Class.forName(t.replace('/', '.'));
                    default -> throw new ClassNotFoundException(t);
                };
            }
            return out;
        }

        private boolean syncShadowFields(Object target, boolean readFromTarget) {
            if (target == null || shadowFields.isEmpty()) {
                return false;
            }
            boolean any = false;
            for (String[] sf : shadowFields) {
                String name = sf[0];
                try {
                    java.lang.reflect.Field mixinField = instance.getClass().getDeclaredField(name);
                    java.lang.reflect.Field targetField = target.getClass().getDeclaredField(name);
                    mixinField.setAccessible(true);
                    targetField.setAccessible(true);
                    if (!mixinField.getType().equals(targetField.getType())) {
                        continue;
                    }
                    if (readFromTarget) {
                        mixinField.set(instance, targetField.get(target));
                    } else {
                        Object targetValue = targetField.get(target);
                        Object mixinValue = mixinField.get(instance);
                        // 构造器 RETURN 注入里，mixin 侧的 @Shadow 字段可能还没来得及
                        // 初始化；这时把 null 写回目标会把原版构造器已经建好的 final
                        // 队列/集合清空。只在 mixin 侧确实有值时写回。
                        if (mixinValue == null && targetValue != null) {
                            continue;
                        }
                        targetField.set(target, mixinValue);
                    }
                    any = true;
                } catch (NoSuchFieldException e) {
                    System.out.println("[loader] @Shadow 字段 " + mixinClass + "." + name
                            + " 在目标类里不存在，跳过同步");
                } catch (Throwable t) {
                    System.out.println("[loader] @Shadow 字段 " + name + " 同步失败: " + t);
                }
            }
            return any;
        }
    }

    /**
     * 把 fabric.mod.json 的 "jars" 条目解到临时目录，返回它们的 URL。
     * 解到固定目录是为了同一份模组重跑时不用反复建新临时目录；被占用时退回一次性文件。
     */
    private static List<URL> extractNestedJars(Path jar, String json) {
        return extractJars(jar, jsonStringArray(json, "jars"), jar.getFileName().toString());
    }

    /** Forge / NeoForge 的内层 jar 清单。读不到就当没有。 */
    private static List<String> jarJarEntries(Path jar) {
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry e = zf.getEntry("META-INF/jarjar/metadata.json");
            if (e == null) {
                return List.of();
            }
            String meta = new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
            return jsonStringValues(meta, "path");
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<URL> extractJars(Path jar, List<String> entries, String label) {
        List<URL> out = new ArrayList<>();
        if (entries.isEmpty()) {
            return out;
        }
        String base = label.replaceAll("[^A-Za-z0-9._-]", "_");
        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "mcbridge-nested", base);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            PROBLEMS.add(base + ": nested dir -> " + e);
            return out;
        }
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            for (String name : entries) {
                ZipEntry entry = zf.getEntry(name);
                if (entry == null) {
                    System.out.println("[loader] " + base + " nested jar missing: " + name);
                    continue;
                }
                Path target = dir.resolve(Path.of(name).getFileName().toString());
                try (InputStream in = zf.getInputStream(entry)) {
                    Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException locked) {
                    // 上一次启动的 JVM 还没放手时，改写到一次性临时文件
                    target = Files.createTempFile("mcbridge-nested-", ".jar");
                    try (InputStream in = zf.getInputStream(entry)) {
                        Files.copy(in, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
                out.add(target.toUri().toURL());
            }
        } catch (IOException e) {
            PROBLEMS.add(base + ": nested jars -> " + e);
        }
        System.out.println("[loader] " + base + " nested jars = " + out.size());
        return out;
    }

    /** 取出 JSON 里所有 "key": "value" 的字符串值（同一个键可以出现多次）。 */
    private static List<String> jsonStringValues(String json, String key) {
        List<String> out = new ArrayList<>();
        String needle = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int k = json.indexOf(needle, from);
            if (k < 0) {
                return out;
            }
            int colon = json.indexOf(':', k + needle.length());
            if (colon < 0) {
                return out;
            }
            int q1 = json.indexOf('"', colon + 1);
            if (q1 < 0) {
                return out;
            }
            int q2 = json.indexOf('"', q1 + 1);
            if (q2 < 0) {
                return out;
            }
            out.add(json.substring(q1 + 1, q2));
            from = q2 + 1;
        }
    }

    /** 在 jar 里找带 @Mod(modId) 的类；只认 id 对得上的，找不到返回 null。 */
    private static String findModClass(Path jar, String modId) {
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (!name.endsWith(".class") || name.contains("$")) {
                    continue;
                }
                byte[] bytes;
                try (InputStream in = zf.getInputStream(e)) {
                    bytes = in.readAllBytes();
                }
                ClassAnnotations.Info info;
                try {
                    info = ClassAnnotations.read(bytes);
                } catch (Throwable broken) {
                    continue;
                }
                if (info.modIds.contains(modId)) {
                    return name.substring(0, name.length() - 6);
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    /** 目标类里按方法名找描述符；找不到返回 null。 */
    /** 描述符里的参数类型列表（数组按整体算一项）；用于匹配处理方法签名。 */
    private static List<String> descriptorTypes(String args) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < args.length()) {
            int start = i;
            while (args.charAt(i) == '[') {
                i++;
            }
            if (args.charAt(i) == 'L') {
                i = args.indexOf(';', i) + 1;
            } else {
                i++;
            }
            out.add(args.substring(start, i));
        }
        return out;
    }

    private static String findMethodDesc(String targetInternal, String name) {
        byte[] bytes = classBytesOf(targetInternal);
        if (bytes == null) {
            return null;
        }
        for (String[] m : mcbridge.bridgemap.ClassFile.parse(bytes).methods()) {
            if (name.equals(m[0])) {
                return m[1];
            }
        }
        return null;
    }

    /** 目标类字节；先问宿主 classpath，再问每个模组自己的加载器（支持模组内目标类）。 */
    private static byte[] classBytesOf(String internal) {
        byte[] fromHost = bytesFrom(ClassLoader.getSystemClassLoader(), internal);
        if (fromHost != null) {
            return fromHost;
        }
        for (URLClassLoader l : LOADERS.values()) {
            byte[] b = bytesFrom(l, internal);
            if (b != null) {
                return b;
            }
        }
        return null;
    }

    private static byte[] bytesFrom(ClassLoader cl, String internal) {
        try (InputStream in = cl.getResourceAsStream(internal + ".class")) {
            return in == null ? null : in.readAllBytes();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 目标方法里的 return 指令条数；类或方法找不到返回 -1。 */
    private static int returnCountOf(String targetInternal, String name, String desc) {
        byte[] bytes = classBytesOf(targetInternal);
        if (bytes == null) {
            return -1;
        }
        try {
            return mcbridge.bridgemap.ClassFile.parse(bytes).returnCount(name, desc);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 目标方法的 access_flags；找不到返回 -1。 */
    private static int methodFlagsOf(String targetInternal, String name, String desc) {
        byte[] bytes = classBytesOf(targetInternal);
        if (bytes == null) {
            return -1;
        }
        try {
            return mcbridge.bridgemap.ClassFile.parse(bytes).methodFlags(name, desc);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 取 JSON 里某个键的字符串数组；元素既可能是 "a.json"，也可能是 {"config":"a.json"}。 */
    private static List<String> jsonStringArray(String json, String key) {
        List<String> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        int i = json.indexOf("\"" + key + "\"");
        if (i < 0) {
            return out;
        }
        int lb = json.indexOf('[', i);
        if (lb < 0) {
            return out;
        }
        int depth = 1;
        int p = lb + 1;
        StringBuilder cur = new StringBuilder();
        while (p < json.length() && depth > 0) {
            char c = json.charAt(p++);
            if (c == '[' || c == '{') {
                depth++;
                cur.append(c);
            } else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    break;
                }
                cur.append(c);
            } else if (c == ',' && depth == 1) {
                addQuoted(out, cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        addQuoted(out, cur.toString());
        return out;
    }

    private static void addQuoted(List<String> out, String chunk) {
        // fabric.mod.json 的 mixins 既可以是字符串，也可以是
        // {"config": "...", "environment": "client"} 对象。对象里 "config"
        // 不一定排在 "environment" 前面，不能简单取第一个冒号后的字符串。
        if (chunk.trim().startsWith("{")) {
            int ck = chunk.indexOf("\"config\"");
            if (ck >= 0) {
                int colon = chunk.indexOf(':', ck + 8);
                int q1 = chunk.indexOf('"', colon + 1);
                int q2 = q1 < 0 ? -1 : chunk.indexOf('"', q1 + 1);
                if (q2 > q1) {
                    String s = chunk.substring(q1 + 1, q2);
                    if (!s.isBlank()) {
                        out.add(s);
                    }
                }
            }
            // fabric.mod.json 的 "jars" 数组元素是 {"file": "..."}，
            // 不是 "config"；只认 config 会把嵌套库整段漏掉。
            int fk = chunk.indexOf("\"file\"");
            if (fk >= 0) {
                int colon = chunk.indexOf(':', fk + 6);
                int q1 = chunk.indexOf('"', colon + 1);
                int q2 = q1 < 0 ? -1 : chunk.indexOf('"', q1 + 1);
                if (q2 > q1) {
                    String s = chunk.substring(q1 + 1, q2);
                    if (!s.isBlank()) {
                        out.add(s);
                    }
                }
            }
            return;
        }
        int from = chunk.indexOf(':');
        int q1 = chunk.indexOf('"', from < 0 ? 0 : from + 1);
        if (q1 < 0) {
            return;
        }
        int q2 = chunk.indexOf('"', q1 + 1);
        if (q2 < 0) {
            return;
        }
        String s = chunk.substring(q1 + 1, q2);
        if (!s.isBlank()) {
            out.add(s);
        }
    }

    /**
     * 把 mod 声明的 mixin 登记成"目标类 + 注入点 + 到时候干什么"。
     * 声明写在 fabric.mod.json 的 mcbridge:mixins 里，每条四个字段。
     */
    private static void registerMixins(String id, URLClassLoader loader, List<String[]> specs) {
        if (specs == null) {
            return;
        }
        // 先把所有注入点登记齐，再谈加载处理类。
        //
        // 这一步的顺序是有血的教训的：上一版在这里直接 loader.loadClass(handler)，
        // 而类校验（verification）会顺着方法体里的类型引用把 MinecraftServer 也载进来。
        // 那一刻类被 JVM 定义掉、却没被注入，后面真正的加载只会拿到缓存 —— 于是
        // loadLevel 的钩子永远不响。现在改成：注入点先全登记，处理类等到真要调用时
        // 才加载（见下面的 lazy 分支），扫描阶段完全不碰模组类。
        List<String[]> pending = new ArrayList<>();
        for (String[] spec : specs) {
            String target = spec[0].replace('.', '/');
            String method = spec[1];
            String desc = spec[2];
            String handler = spec[3];
            String at = spec.length > 4 ? spec[4] : "HEAD";
            String marker = "mixin:" + id + ":" + handler;
            SPECS.computeIfAbsent(target, k -> new ArrayList<>())
                    .add(new String[]{method, desc, marker, at});
            pending.add(new String[]{spec[0], method, desc, handler, at, marker});
            System.out.println("[loader] mixin " + at + " " + target + "#" + method + " -> " + handler);
        }

        for (String[] p : pending) {
            String handler = p[3];
            String marker = p[5];
            int sep = handler.indexOf("::");
            String cls = sep < 0 ? handler : handler.substring(0, sep);
            String mth = sep < 0 ? "onInject" : handler.substring(sep + 2);
            HOOKS.put(marker, () -> {
                try {
                    Class<?> c = (loader != null)
                            ? loader.loadClass(cls)
                            : Class.forName(cls);
                    Method m = c.getMethod(mth);
                    m.invoke(null);
                } catch (Throwable e) {
                    Throwable cause = e.getCause() == null ? e : e.getCause();
                    System.out.println("[loader] mixin " + handler + " threw: " + cause);
                }
            });
        }
    }

    public static boolean isLoaded(String modId) {
        return modId != null && (ENTRIES.containsKey(modId) || LOADERS.containsKey(modId)
                || VERSIONS.containsKey(modId) || PLATFORM_IDS.contains(modId));
    }

    /** 同一错误只打印前 3 次，第 4 次给一行汇总，之后安静。 */
    static void warnOnce(String key, String message) {
        Integer oldN = WARN_COUNTS.get(key); int n = (oldN == null ? 0 : oldN) + 1; WARN_COUNTS.put(key, n);
        if (n <= 3) {
            System.out.println(message);
        } else if (n == 4) {
            System.out.println("[loader] (suppressed further repeats: " + key + ")");
        }
    }

    /** 已加载（或已扫描）模组的版本字符串；FabricLoader 桩用。 */
    public static String versionOf(String modId) {
        return VERSIONS.get(modId);
    }

    public static int count() {
        return ENTRIES.size();
    }

    /** 这个类有没有模组要往它身上注入东西。 */
    public static boolean isMixinTarget(String internalName) {
        return SPECS.containsKey(internalName);
    }

    /** 这个类有没有 @Redirect 改写。 */
    public static boolean hasRedirects(String internalName) {
        return REDIRECTS.containsKey(internalName);
    }

    /** 这个类有没有 @Redirect(FIELD) 改写。 */
    public static boolean hasFieldRedirects(String internalName) {
        return FIELDREDIRECTS.containsKey(internalName);
    }

    public static List<String[]> fieldRedirectsFor(String internalName) {
        return FIELDREDIRECTS.getOrDefault(internalName, List.of());
    }

    /** 这个类有没有 @ModifyArg 改写。 */
    public static boolean hasModifyArgs(String internalName) {
        return MODIFYARGS.containsKey(internalName);
    }

    public static List<String[]> modifyArgsFor(String internalName) {
        return MODIFYARGS.getOrDefault(internalName, List.of());
    }

    /** @ModifyArg 桥触发的动作：把 args[index] 交给处理方法，返回替换值。 */
    public static Object modifyArgValue(String marker, Object[] args, int index) {
        RedirectHook hook = MODIFYARG_HOOKS.get(marker);
        if (hook == null) {
            return index >= 0 && index < args.length ? args[index] : null;
        }
        return hook.applyArg(args, index);
    }

    /** @Redirect 的改写描述；没有返回空表。 */
    public static List<String[]> redirectsFor(String internalName) {
        return REDIRECTS.getOrDefault(internalName, List.of());
    }

    /** 按 mixin 简单类名取一个已经创建过的共享实例（给 Hook 的兜底修复用）。 */
    public static Object sharedMixin(String simpleName) {
        return sharedMixinByClass(simpleName, true);
    }

    /** fullName 优先精确匹配；allowSimple 为 true 时也接受 simpleName 匹配。 */
    public static Object sharedMixinByClass(String name, boolean allowSimple) {
        synchronized (MIXIN_INSTANCES) {
            for (Object instance : MIXIN_INSTANCES.values()) {
                if (instance == null) {
                    continue;
                }
                String cn = instance.getClass().getName();
                if (cn.equals(name) || (allowSimple && instance.getClass().getSimpleName().equals(name))) {
                    return instance;
                }
            }
        }
        return null;
    }

    /** 目标类接口桥的运行时入口：反射调用共享 mixin 实例上的同名方法。 */
    public static Object callMixin(Object target, String mixinClass, String methodName,
                                   String methodDesc, Object[] args) {
        URLClassLoader loader = MIXIN_LOADERS.get(mixinClass);
        if (loader == null) {
            throw new IllegalStateException("mixin loader not registered: " + mixinClass);
        }
        Object instance;
        synchronized (MIXIN_INSTANCES) {
            String key = System.identityHashCode(loader) + ":" + mixinClass;
            instance = MIXIN_INSTANCES.get(key);
            if (instance == null) {
                try {
                    Class<?> c = loader.loadClass(mixinClass);
                    java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
                    ctor.setAccessible(true);
                    instance = ctor.newInstance();
                    MIXIN_INSTANCES.put(key, instance);
                } catch (Throwable t) {
                    throw new IllegalStateException("cannot create mixin instance " + mixinClass, t);
                }
            }
        }
        try {
            for (Method m : instance.getClass().getDeclaredMethods()) {
                if (m.getName().equals(methodName) && descriptorOf(m).equals(methodDesc)) {
                    m.setAccessible(true);
                    boolean synced = syncAllMixinFields(target, instance, true);
                    Object previous = Hook.swapShadowTarget(target);
                    try {
                        return m.invoke(instance, args == null ? new Object[0] : args);
                    } finally {
                        Hook.restoreShadowTarget(previous);
                        if (synced) {
                            syncAllMixinFields(target, instance, false);
                        }
                    }
                }
            }
            throw new NoSuchMethodException(mixinClass + "#" + methodName + methodDesc);
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            warnOnce("bridge:" + mixinClass + "#" + methodName,
                    "[loader] interface bridge " + mixinClass + "#" + methodName
                            + methodDesc + " threw: " + cause);
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        }
    }

    /**
     * 接口桥调用前把目标对象上同名同类型的字段灌进共享 mixin 实例；调用后再写回。
     * 这就是 @Shadow 字段在接口方法里的最小同步；@Unique 字段（目标类里没有）不参与。
     */
    private static String debugField(Object o, String name) {
        try {
            java.lang.reflect.Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(o);
            return v == null ? "null" : v.getClass().getSimpleName() + "@" + Integer.toHexString(System.identityHashCode(v));
        } catch (Throwable t) {
            return "?" + t.getClass().getSimpleName();
        }
    }

    private static boolean syncAllMixinFields(Object target, Object instance, boolean readFromTarget) {
        boolean any = false;
        for (java.lang.reflect.Field mf : instance.getClass().getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(mf.getModifiers())) {
                continue;
            }
            try {
                java.lang.reflect.Field tf = target.getClass().getDeclaredField(mf.getName());
                if (!mf.getType().equals(tf.getType())) {
                    continue;
                }
                mf.setAccessible(true);
                tf.setAccessible(true);
                if (readFromTarget) {
                    mf.set(instance, tf.get(target));
                } else {
                    tf.set(target, mf.get(instance));
                }
                any = true;
            } catch (Throwable ignored) {
            }
        }
        return any;
    }

    private static String descriptorOf(Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) {
            sb.append(descriptorOf(p));
        }
        sb.append(')').append(descriptorOf(m.getReturnType()));
        return sb.toString();
    }

    private static String descriptorOf(Class<?> c) {
        if (c == void.class) return "V";
        if (c == boolean.class) return "Z";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == short.class) return "S";
        if (c == int.class) return "I";
        if (c == long.class) return "J";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        if (c.isArray()) return c.getName().replace('.', '/');
        return "L" + c.getName().replace('.', '/') + ";";
    }

    /** @Redirect 桥触发的动作：找到 marker 对应的处理方法，把 receiver 交给它。 */
    public static Object redirectValue(String marker, Object receiver) {
        RedirectHook hook = REDIRECT_HOOKS.get(marker);
        if (hook == null) {
            return null;
        }
        return hook.apply(receiver);
    }

    /** 带参数的 @Redirect：receiver 之外的参数由桥装箱后一起交过来。 */
    public static Object redirectValue(String marker, Object receiver, Object[] args) {
        RedirectHook hook = REDIRECT_HOOKS.get(marker);
        if (hook == null) {
            return null;
        }
        return hook.apply(receiver, args);
    }

    /** 静态目标调用的 @Redirect：没有 receiver，参数数组从 0 开始。 */
    public static Object redirectValueStatic(String marker, Object[] args) {
        RedirectHook hook = REDIRECT_HOOKS.get(marker);
        if (hook == null) {
            return null;
        }
        return hook.applyStatic(args);
    }

    public static List<String[]> specsFor(String internalName) {
        return SPECS.getOrDefault(internalName, List.of());
    }

    /** transformer 用：这个宿主类要应用哪些 Access Widener 规则。 */
    public static List<String[]> awRulesFor(String internalName) {
        return AW_RULES.getOrDefault(internalName, List.of());
    }

    /** 某个 marker 被触发时该执行什么；没有就返回 null。 */
    public static Runnable hookFor(String marker) {
        return HOOKS.get(marker);
    }

    /** 带"目标对象"的钩子；注入序列里带了 aload_0 时用这个。 */
    public static java.util.function.Consumer<Object> targetHookFor(String marker) {
        return TARGET_HOOKS.get(marker);
    }

    /** 注册窗口阶段：跑 main 入口；client-only 留给 startClientAll。 */
    private static volatile boolean LATE_WINDOW = false;

    /** 是否已经进入“注册表冻结后补注册”的窗口。 */
    public static boolean isLateWindow() {
        return LATE_WINDOW;
    }

    public static int entryCount() {
        return ENTRIES.size();
    }

    /** 读 META-INF/accesstransformer.cfg；失败就当这个 mod 没有 AT。 */
    private static void loadAccessTransformers(Path jar) {
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.zip.ZipEntry entry = zf.getEntry("META-INF/accesstransformer.cfg");
            if (entry == null) return;
            String text;
            try (java.io.InputStream in = zf.getInputStream(entry)) {
                text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            int added = 0;
            for (String raw : text.split("\\R")) {
                String line = raw;
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\s+");
                if (parts.length < 2) continue;
                String access = parts[0];
                if (!access.startsWith("public") && !access.startsWith("protected")) continue;
                String target = parts[1].replace('.', '/');
                if (parts.length == 2) {
                    ACCESS_TRANSFORMERS.computeIfAbsent(target, k -> new ArrayList<>())
                            .add(new String[]{"accessible", "class", "", ""});
                    added++;
                    continue;
                }
                String member = parts[2];
                int paren = member.indexOf('(');
                if (paren >= 0) {
                    String name = member.substring(0, paren);
                    String desc = member.substring(paren);
                    ACCESS_TRANSFORMERS.computeIfAbsent(target, k -> new ArrayList<>())
                            .add(new String[]{"accessible", "method", name, desc});
                } else {
                    ACCESS_TRANSFORMERS.computeIfAbsent(target, k -> new ArrayList<>())
                            .add(new String[]{"accessible", "field", member, ""});
                }
                added++;
            }
            if (added > 0) {
                System.out.println("[loader] NeoForge/Forge AT loaded " + added
                        + " rule(s) from " + jar.getFileName());
            }
        } catch (Throwable t) {
            System.out.println("[loader] AT read failed for " + jar.getFileName() + ": " + t);
        }
    }

    /** 在 Agent 的 transform 里调用；返回 null 表示这个类没有匹配的 AT。 */
    public static byte[] applyAccessTransformers(String internalName, byte[] bytes) {
        List<String[]> rules = ACCESS_TRANSFORMERS.get(internalName);
        if (rules == null || rules.isEmpty()) return null;
        try {
            mcbridge.bridgemap.ClassFile cf = mcbridge.bridgemap.ClassFile.parse(bytes);
            int changed = cf.applyAccessWidener(rules);
            if (changed > 0) {
                System.out.println("[loader] AT applied " + changed + " change(s) to "
                        + internalName.replace('/', '.'));
                return cf.toBytes();
            }
        } catch (Throwable t) {
            System.out.println("[loader] AT apply failed for " + internalName + ": " + t);
        }
        return null;
    }

    /** 扫 NeoForge jar 里的 @EventBusSubscriber 类；不在这里加载，避免注册表未就绪。 */
    private static List<String> scanNeoSubscribers(Path jar) {
        List<String> out = new ArrayList<>();
        String marker = "Lnet/neoforged/fml/common/EventBusSubscriber;";
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class")) continue;
                try (java.io.InputStream in = zf.getInputStream(entry)) {
                    byte[] bytes = in.readAllBytes();
                    if (!containsAscii(bytes, marker)) continue;
                }
                out.add(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
            }
        } catch (Throwable t) {
            System.out.println("[loader] neo subscriber scan failed for " + jar.getFileName()
                    + ": " + t);
        }
        return out;
    }

    private static boolean containsAscii(byte[] data, String text) {
        byte[] needle = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    /** 把 @EventBusSubscriber 类注册进 NeoForge 的事件总线。 */
    private static void registerNeoSubscribers() {
        if (NEO_SUBSCRIBERS.isEmpty()) return;
        Class<?> busClass;
        Object bus;
        try {
            busClass = Class.forName("net.neoforged.bus.api.EventBus");
            bus = busClass.getField("INSTANCE").get(null);
        } catch (Throwable t) {
            System.out.println("[loader] neo event bus unavailable: " + t);
            return;
        }
        for (Map.Entry<String, List<String>> e : NEO_SUBSCRIBERS.entrySet()) {
            ClassLoader loader = LOADERS.get(e.getKey());
            if (loader == null) continue;
            for (String className : e.getValue()) {
                try {
                    Class<?> c = Class.forName(className, false, loader);
                    Object instance = c.getDeclaredConstructor().newInstance();
                    busClass.getMethod("register", Object.class).invoke(bus, instance);
                } catch (NoSuchMethodException noCtor) {
                    try {
                        busClass.getMethod("register", Class.class).invoke(bus, c(className, loader));
                    } catch (Throwable t) {
                        System.out.println("[loader] neo subscriber skipped " + className + ": " + t);
                    }
                } catch (Throwable t) {
                    Throwable cause = t.getCause() == null ? t : t.getCause();
                    System.out.println("[loader] neo subscriber failed " + className + ": " + cause);
                }
            }
        }
    }

    private static Class<?> c(String name, ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(name, false, loader);
    }

    /** 反射派发 NeoForge 生命周期事件；没有 forgeapi（meta 模式）时静默跳过。 */
    private static void fireNeoLifecycle(String eventClassName, String label) {
        if (!PLATFORMS.containsValue("neoforge")) return;
        if (label.equals("FMLCommonSetupEvent") && neoCommonSetupFired) return;
        if (label.equals("FMLClientSetupEvent") && neoClientSetupFired) return;
        if (label.equals("FMLLoadCompleteEvent") && neoLoadCompleteFired) return;
        try {
            Class<?> busClass = Class.forName("net.neoforged.bus.api.EventBus");
            Object bus = busClass.getField("INSTANCE").get(null);
            Class<?> eventClass = Class.forName(eventClassName);
            Object event = eventClass.getConstructor().newInstance();
            Class<?> base = Class.forName("net.neoforged.bus.api.Event");
            busClass.getMethod("post", base).invoke(bus, event);
            if (label.equals("FMLCommonSetupEvent")) neoCommonSetupFired = true;
            if (label.equals("FMLClientSetupEvent")) neoClientSetupFired = true;
            if (label.equals("FMLLoadCompleteEvent")) neoLoadCompleteFired = true;
            int count = 0;
            try {
                count = (int) busClass.getMethod("listenerCount").invoke(bus);
            } catch (Throwable ignored) {
            }
            System.out.println("[loader] neo " + label + " dispatched to " + count + " listener(s)");
        } catch (ClassNotFoundException e) {
            // meta 模式没有把 forgeapi 放进 system loader，不是错误。
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            System.out.println("[loader] neo " + label + " failed: " + cause);
        }
    }

    /**
     * 把已经装载起来的模组登记进 net.neoforged.fml.ModList。
     * 真实 FML 在模块层扫描 jar 后自然得到这份清单；ModWeft 没有模块层，
     * 所以由这里按 VERSIONS（id → 版本）逐条 install，
     * 让模组里的 ModList.get().isLoaded(...) / getMods() / getVersion() 读到真实数据。
     */
    private static void installNeoModList() {
        try {
            Class<?> listCls = Class.forName("net.neoforged.fml.ModList");
            listCls.getMethod("clear").invoke(null);
            java.lang.reflect.Method install =
                    listCls.getMethod("install", String.class, String.class, String.class);
            install.invoke(null, "minecraft", "Minecraft",
                    System.getProperty("mcbridge.mcversion", "26.3"));
            install.invoke(null, "neoforge", "NeoForge", "26.3.0.119");
            int count = 0;
            for (java.util.Map.Entry<String, String> e : VERSIONS.entrySet()) {
                install.invoke(null, e.getKey(),
                        DISPLAY_NAMES.getOrDefault(e.getKey(), e.getKey()), e.getValue());
                count++;
            }
            System.out.println("[loader] ModList installed " + count + " mod(s): "
                    + VERSIONS.keySet());
        } catch (ClassNotFoundException e) {
            // meta 模式没有把 forgeapi 放进 system loader，不是错误。
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            System.out.println("[loader] ModList install skipped: " + cause);
        }
    }

    /**
     * NeoForge 的注册窗口：模组构造完成后，对每个注册表派发 RegisterEvent。
     * 真实 FML 在注册表冻结前做这件事；ModWeft 的注册窗口在 bootStrap 尾部，
     * 注册表已冻结，但 MappedRegistry.validateWrite 已被 Agent 空化，
     * Registry.register 仍能写入。
     */
    private static void fireNeoRegisterEvents() {
        if (NEO_JARS.isEmpty()) {
            return;
        }
        try {
            Class<?> eventClass = Class.forName("net.neoforged.neoforge.registries.RegisterEvent");
            Class<?> busClass = Class.forName("net.neoforged.bus.api.EventBus");
            Class<?> eventBase = Class.forName("net.neoforged.bus.api.Event");
            Object bus = busClass.getField("INSTANCE").get(null);
            java.lang.reflect.Method post = busClass.getMethod("post", eventBase);
            java.lang.reflect.Constructor<?> ctor = eventClass.getConstructor(
                    Class.forName("net.minecraft.resources.ResourceKey"),
                    Class.forName("net.minecraft.core.Registry"));

            Class<?> bir = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Object root = bir.getField("REGISTRY").get(null);
            java.lang.reflect.Method keySet = root.getClass().getMethod("registryKeySet");
            java.lang.reflect.Method getValue = root.getClass().getMethod(
                    "getValue", Class.forName("net.minecraft.resources.ResourceKey"));
            java.util.Set<?> keys = (java.util.Set<?>) keySet.invoke(root);
            int fired = 0;
            for (Object key : keys) {
                Object registry = getValue.invoke(root, key);
                if (registry == null) {
                    continue;
                }
                Object event = ctor.newInstance(key, registry);
                post.invoke(bus, event);
                fired++;
            }
            System.out.println("[loader] neo RegisterEvent dispatched for " + fired + " registries");
        } catch (ClassNotFoundException e) {
            // 纯 Fabric / 原版环境没有 NeoForge，静默跳过。
        } catch (Throwable t) {
            System.out.println("[loader] neo RegisterEvent dispatch failed: " + t);
        }
    }

    /**
     * 能力注册窗口。真实 NeoForge 在模组构造后派发一次；
     * provider 由 {@code RegisterCapabilitiesEvent} 写进各个 Capability 的 map。
     */
    private static void fireNeoCapabilityEvents() {
        if (NEO_JARS.isEmpty()) {
            return;
        }
        try {
            Class<?> eventClass = Class.forName("net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent");
            Class<?> busClass = Class.forName("net.neoforged.bus.api.EventBus");
            Class<?> eventBase = Class.forName("net.neoforged.bus.api.Event");
            Object bus = busClass.getField("INSTANCE").get(null);
            java.lang.reflect.Method post = busClass.getMethod("post", eventBase);
            java.lang.reflect.Constructor<?> ctor = eventClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            post.invoke(bus, ctor.newInstance());
            System.out.println("[loader] neo RegisterCapabilitiesEvent dispatched");
        } catch (ClassNotFoundException e) {
            // 没有 NeoForge 能力类，静默跳过。
        } catch (Throwable t) {
            System.out.println("[loader] neo RegisterCapabilitiesEvent dispatch failed: " + t);
        }
    }

    public static void startAll() {
        if (started) {
            System.out.println("[loader] startAll already started");
            return;
        }
        Agent.refreshLoadedClasses();
        if (!Boolean.getBoolean("mcbridge.meta")) {
            // In meta mode Fabric Loader runs fabric-recipe-api-v1's own
            // ModInitializer.  Running this shim as well registers fabric:all
            // twice.
            Hook.initFabricRecipe();
        }
        LATE_WINDOW = true;
        started = true;
        registerNeoSubscribers();
        LoadingScreen.update(55, "Starting mods",
                (ENTRIES.size() - CLIENT_ONLY.size()) + " main entr(y/ies)");
        LoadingScreen.log("registry window open");
        runEntries(false, "[loader] starting "
                + (ENTRIES.size() - CLIENT_ONLY.size()) + " main mod(s)");
        System.out.println("[loader] all main mods started");
        installNeoModList();
        fireNeoRegisterEvents();
        fireNeoCapabilityEvents();
        fireNeoLifecycle("net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
                "FMLCommonSetupEvent");
        LoadingScreen.update(76, "Main mods started", "waiting for client window");
        if (ENTRIES.containsKey("twilightforest")) {
            Hook.installFabricDynamicRegistries();
            Hook.fixCreativeTabPositions();
            Hook.dumpRegistryNulls("FLUID");
            Hook.dumpRegistryNulls("BLOCK");
            Hook.dumpRegistryNulls("ITEM");
            Hook.dumpRegistryNulls("STRUCTURE_PLACEMENT");
            Hook.dumpRegistryNulls("DATA_COMPONENT_TYPE");
            Hook.checkRegistryKey("DATA_COMPONENT_TYPE", "twilightforest:thrown_projectile");
            Hook.checkRegistryKey("STRUCTURE_PLACEMENT", "twilightforest:landmark_grid");
            Hook.checkRegistryKey("ATTRIBUTE", "twilightforest:clone_count");
        }
    }

    /**
     * 客户端初始化阶段：Minecraft 实例与窗口已经存在，client-only 模组可以
     * 安全地读 Minecraft.getInstance().getWindow()。Sodium 就是这一类。
     */
    public static void startClientAll() {
        if (clientStarted) {
            return;
        }
        clientStarted = true;
        LoadingScreen.update(82, "Starting client", "Minecraft window is ready");
        fireNeoLifecycle("net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
                "FMLClientSetupEvent");
        if (CLIENT_ENTRIES.isEmpty()) {
            LoadingScreen.update(96, "Client ready", "no client entrypoints");
            fireFabricClientStarted();
            fireNeoLifecycle("net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
                    "FMLLoadCompleteEvent");
            LoadingScreen.finishAndClose("Minecraft is starting");
            return;
        }
        System.out.println("[loader] starting " + CLIENT_ENTRIES.size() + " client entrypoint set(s)");
        LoadingScreen.log("starting " + CLIENT_ENTRIES.size() + " client entrypoint set(s)");
        int done = 0;
        for (String id : order()) {
            List<Runnable> actions = CLIENT_ENTRIES.get(id);
            if (actions == null) {
                continue;
            }
            done++;
            LoadingScreen.update(82 + 13 * done / Math.max(1, CLIENT_ENTRIES.size()),
                    "Starting client", id);
            for (Runnable r : actions) {
                try {
                    r.run();
                } catch (Throwable t) {
                    System.out.println("[loader] " + id + " client failed: " + t);
                }
            }
        }
        System.out.println("[loader] all client entrypoints started");
        LoadingScreen.update(96, "Client entrypoints started", "dispatching Fabric CLIENT_STARTED");
        fireFabricClientStarted();
        fireNeoLifecycle("net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
                "FMLLoadCompleteEvent");
        LoadingScreen.finishAndClose("Minecraft is starting");
    }

    private static boolean fabricClientStartedFired;
    private static boolean fabricClientStoppingFired;

    /**
     * Fabric API 的 CLIENT_STARTED 事件。ModWeft 不执行 fabric-api 各模块的初始化，
     * 也没有它的客户端生命周期 mixin，所以这个事件永远不会自己触发；Sodium 这类
     * 把配置和渲染器初始化挂在 CLIENT_STARTED 上的模组会“入口跑了但配置全空”，
     * 表现为主菜单正常、进世界 NPE。这里在客户端入口跑完后手动派发一次。
     */
    private static void fireFabricClientStarted() {
        if (fabricClientStartedFired) {
            return;
        }
        fabricClientStartedFired = true;
        fireFabricClientEvent("CLIENT_STARTED", "onClientStarted");
        try {
            Runtime.getRuntime().addShutdownHook(
                    new Thread(ModLoader::fireFabricClientStopping, "ModWeft-Fabric-ClientStopping"));
        } catch (Throwable t) {
            System.out.println("[loader] fabric CLIENT_STOPPING hook not installed: " + t);
        }
    }

    private static void fireFabricClientStopping() {
        // 退出游戏时服务端也跟着停；先补服务端的两个停机事件再派发客户端停止。
        fireFabricServerStoppedIfNeeded(true);
        if (fabricClientStoppingFired) {
            return;
        }
        fabricClientStoppingFired = true;
        fireFabricClientEvent("CLIENT_STOPPING", "onClientStopping");
    }

    private static boolean fabricServerStartingFired;
    private static boolean fabricServerStartedFired;
    private static boolean fabricServerStoppingFired;
    private static boolean fabricServerStoppedFired;

    /**
     * 世界退出时补发 SERVER_STOPPING / SERVER_STOPPED。
     *
     * <p>MinecraftServer 整个类会被 Mixin 重写，我们的 stopServer 钩子留不住；
     * 回到主菜单时服务端一定已经停了，用它当收尾点。
     */
    public static void fireFabricServerStoppedIfNeeded() {
        fireFabricServerStoppedIfNeeded(false);
    }

    /**
     * @param force JVM 退出时强制派发，不去查当前是否还在世界里
     */
    public static void fireFabricServerStoppedIfNeeded(boolean force) {
        if (!fabricServerStartedFired || fabricServerStoppedFired) {
            return;
        }
        Object server = null;
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc != null) {
                java.lang.reflect.Method get = mcClass.getMethod("getSingleplayerServer");
                server = get.invoke(mc);
            }
        } catch (Throwable ignored) {
            // 没进过世界或没有单人服务端
        }
        if (server != null && !force) {
            // 还在世界里，不是退出。
            return;
        }
        Object last = lastServer;
        if (last == null) {
            return;
        }
        if (!fabricServerStoppingFired) {
            fabricServerStoppingFired = true;
            fireFabricServerEvent("SERVER_STOPPING", "onServerStopping", last);
        }
        fabricServerStoppedFired = true;
        fireFabricServerEvent("SERVER_STOPPED", "onServerStopped", last);
    }

    private static Object lastServer;

    /** MinecraftServer 生命周期钩子的统一入口，marker 由 Agent 注入。 */
    public static void fireFabricServerMarker(String marker, Object server) {
        if (server == null) {
            return;
        }
        lastServer = server;
        switch (marker) {
            case "agent:fabric-server-starting" -> {
                if (fabricServerStartingFired) {
                    return;
                }
                fabricServerStartingFired = true;
                fireFabricServerEvent("SERVER_STARTING", "onServerStarting", server);
            }
            case "agent:fabric-server-started" -> {
                if (fabricServerStartedFired) {
                    return;
                }
                fabricServerStartedFired = true;
                fireFabricServerEvent("SERVER_STARTED", "onServerStarted", server);
            }
            case "agent:fabric-server-stopping" -> {
                if (fabricServerStoppingFired) {
                    return;
                }
                fabricServerStoppingFired = true;
                fireFabricServerEvent("SERVER_STOPPING", "onServerStopping", server);
            }
            case "agent:fabric-server-stopped" -> {
                if (fabricServerStoppedFired) {
                    return;
                }
                fabricServerStoppedFired = true;
                fireFabricServerEvent("SERVER_STOPPED", "onServerStopped", server);
            }
            default -> {
            }
        }
    }

    /**
     * 反射调用 ServerLifecycleEvents.&lt;field&gt;.invoker().&lt;method&gt;(MinecraftServer)。
     *
     * <p>真实 Fabric API 的 invoker 是动态代理，直接调方法即可；如果只有我们自己的
     * Event 桩（invoker 为空），退回到 listeners() 逐个调用。
     */
    private static void fireFabricServerEvent(String field, String invokerMethod, Object server) {
        try {
            Class<?> events = Class.forName(
                    "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents");
            Object event = events.getField(field).get(null);
            Object invoker = event.getClass().getMethod("invoker").invoke(event);
            if (invoker != null) {
                for (java.lang.reflect.Method m : invoker.getClass().getMethods()) {
                    if (m.getName().equals(invokerMethod) && m.getParameterCount() == 1
                            && m.getParameterTypes()[0].isInstance(server)) {
                        m.setAccessible(true);
                        m.invoke(invoker, server);
                        System.out.println("[loader] fabric " + field + " dispatched");
                        return;
                    }
                }
            }
            int n = 0;
            try {
                java.lang.reflect.Method ls = event.getClass().getMethod("listeners");
                java.util.List<?> listeners = (java.util.List<?>) ls.invoke(event);
                for (Object l : listeners) {
                    for (java.lang.reflect.Method m : l.getClass().getMethods()) {
                        if (m.getName().equals(invokerMethod) && m.getParameterCount() == 1
                                && m.getParameterTypes()[0].isInstance(server)) {
                            m.setAccessible(true);
                            m.invoke(l, server);
                            n++;
                            break;
                        }
                    }
                }
            } catch (NoSuchMethodException ignored) {
                // 真实 Fabric API 的 ArrayBackedEvent 不暴露 listeners()
            }
            System.out.println("[loader] fabric " + field + " dispatched to " + n + " listener(s)");
        } catch (ClassNotFoundException e) {
            // 没有安装 fabric-api：正常情况，不是错误。
        } catch (Throwable t) {
            System.out.println("[loader] fabric " + field + " failed: " + t);
        }
    }

    /** 反射调用 ClientLifecycleEvents.<field>.invoker().<method>(Minecraft)。 */
    private static void fireFabricClientEvent(String field, String invokerMethod) {
        try {
            Class<?> events = Class.forName(
                    "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents");
            Object event = events.getField(field).get(null);
            Object invoker = event.getClass().getMethod("invoker").invoke(event);
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                System.out.println("[loader] fabric " + field + " skipped: no Minecraft instance");
                return;
            }
            for (java.lang.reflect.Method m : invoker.getClass().getMethods()) {
                if (m.getName().equals(invokerMethod) && m.getParameterCount() == 1) {
                    // Lambda 生成的实现类本身不是 public，直接 invoke 会 IllegalAccessException。
                    m.setAccessible(true);
                    m.invoke(invoker, mc);
                    System.out.println("[loader] fabric " + field + " dispatched");
                    return;
                }
            }
            System.out.println("[loader] fabric " + field + ": invoker method not found");
        } catch (ClassNotFoundException e) {
            // 没有安装 fabric-api：正常情况，不是错误。
        } catch (Throwable t) {
            System.out.println("[loader] fabric " + field + " failed: " + t);
        }
    }

    private static void runEntries(boolean clientPhase, String label) {
        System.out.println(label);
        int total = 0;
        for (String id : order()) {
            if (clientPhase == CLIENT_ONLY.contains(id) && ENTRIES.get(id) != null) {
                total++;
            }
        }
        int done = 0;
        for (String id : order()) {
            if (clientPhase != CLIENT_ONLY.contains(id)) {
                continue;
            }
            List<Runnable> actions = ENTRIES.get(id);
            if (actions == null) {
                continue;
            }
            done++;
            int base = clientPhase ? 82 : 55;
            int span = clientPhase ? 13 : 20;
            LoadingScreen.update(base + span * done / Math.max(1, total),
                    clientPhase ? "Starting client mods" : "Starting mods",
                    "[" + done + "/" + total + "] " + id);
            LoadingScreen.log("start " + id);
            for (Runnable r : actions) {
                try {
                    r.run();
                } catch (Throwable t) {
                    System.out.println("[loader] " + id + " failed: " + t);
                    LoadingScreen.log(id + " failed: " + t);
                }
            }
        }
    }

    /**
     * 依赖优先的启动顺序（Kahn）。
     *
     * 为什么要在意顺序：真加载器里 "A depends B" 保证 B 的 onInitialize 先跑完，
     * 于是 A 初始化时能读到 B 注册的内容。这里没有阶段划分，顺序就是唯一的保证。
     *
     * 声明了但不存在的依赖只报一句，不阻断 —— 平台名（fabricloader / minecraft / forge
     * 之类）本来就不会以模组身份出现在这张表里。
     */
    private static List<String> order() {
        List<String> ids = new ArrayList<>(ENTRIES.keySet());
        // 纯客户端模组（只有 client 入口、没有 main）不在 ENTRIES 里，但它们的
        // 客户端入口同样需要排序执行；Sodium 就是这种形态，漏掉会导致它永远
        // 不初始化（配置全空，进世界 NPE）。
        for (String id : CLIENT_ENTRIES.keySet()) {
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        Map<String, List<String>> edges = new LinkedHashMap<>();
        for (String id : ids) {
            List<String> present = new ArrayList<>();
            for (String dep : DEPENDS.getOrDefault(id, List.of())) {
                if (dep.equals(id) || PLATFORM_IDS.contains(dep)) {
                    continue;
                }
                if (ENTRIES.containsKey(dep) || LOADERS.containsKey(dep)
                        || VERSIONS.containsKey(dep)) {
                    present.add(dep);
                } else {
                    System.out.println("[loader] " + id + " declares dependency '" + dep
                            + "' which is not loaded");
                }
            }
            edges.put(id, present);
        }

        List<String> out = new ArrayList<>();
        while (out.size() < ids.size()) {
            boolean progress = false;
            for (String id : ids) {
                if (out.contains(id)) {
                    continue;
                }
                boolean ready = true;
                for (String dep : edges.get(id)) {
                    if (!out.contains(dep)) {
                        ready = false;
                        break;
                    }
                }
                if (!ready) {
                    continue;
                }
                out.add(id);
                progress = true;
                System.out.println("[loader] order: " + id
                        + (edges.get(id).isEmpty() ? "" : "  (after " + edges.get(id) + ")"));
            }
            if (!progress) {
                for (String id : ids) {
                    if (!out.contains(id)) {
                        System.out.println("[loader] dependency cycle, falling back to id order: " + id);
                        out.add(id);
                    }
                }
            }
        }
        return out;
    }

    /** fabric.mod.json 的 depends 是扁平对象：只取键名，版本约束不管。 */
    private static List<String> jsonDepends(String json) {
        List<String> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        int i = json.indexOf("\"depends\"");
        if (i < 0) {
            return out;
        }
        int open = json.indexOf('{', i);
        if (open < 0) {
            return out;
        }
        int close = json.indexOf('}', open);
        if (close < 0) {
            return out;
        }
        for (String part : json.substring(open + 1, close).split(",")) {
            int q1 = part.indexOf('"');
            if (q1 < 0) {
                continue;
            }
            int q2 = part.indexOf('"', q1 + 1);
            if (q2 < 0) {
                continue;
            }
            out.add(part.substring(q1 + 1, q2));
        }
        return out;
    }

    /** mods.toml / neoforge.mods.toml 的 [[dependencies.<modid>]] 段，只认 modId 那一行。 */
    private static List<String> tomlDepends(String toml, String selfId) {
        List<String> out = new ArrayList<>();
        boolean inDeps = false;
        for (String line : toml.split("\n")) {
            String s = line.trim();
            if (s.startsWith("[[")) {
                inDeps = s.toLowerCase().startsWith("[[dependencies");
                continue;
            }
            if (!inDeps || !s.startsWith("modId")) {
                continue;
            }
            int eq = s.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String v = s.substring(eq + 1).trim();
            if (v.length() > 1 && (v.startsWith("\"") && v.endsWith("\"")
                    || v.startsWith("'") && v.endsWith("'"))) {
                v = v.substring(1, v.length() - 1);
            }
            if (!v.isEmpty() && !v.equals(selfId)) {
                out.add(v);
            }
        }
        return out;
    }

    // ---- 极简 JSON：只认这个文件里出现的形状 ---------------------------

    private static String scalar(String json, String key) {
        String k = "\"" + key + "\"";
        int i = json.indexOf(k);
        if (i < 0) {
            return null;
        }
        int c = json.indexOf(':', i + k.length());
        if (c < 0) {
            return null;
        }
        int q1 = json.indexOf('"', c);
        if (q1 < 0) {
            return null;
        }
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) {
            return null;
        }
        return json.substring(q1 + 1, q2);
    }

    private static void recordExtraEntrypoints(String id, String json) {
        Map<String, List<String>> found = new LinkedHashMap<>();
        for (String key : EXTRA_ENTRYPOINT_KEYS) {
            List<String> names = entrypointArray(json, "\"" + key + "\"");
            if (!names.isEmpty()) {
                found.put(key, names);
            }
        }
        if (!found.isEmpty()) {
            EXTRA_ENTRYPOINTS.put(id, found);
        }
    }

    /**
     * FabricLoader 桩的 getEntrypointContainers 最终会走到这里。
     * ModMenu 和 Sodium 需要的是“入口实例”，不是启动动作，所以这里按需
     * 用该 mod 自己的 URLClassLoader 创建对象，避免把 Iris 提前初始化。
     */
    public static List<Object[]> entrypointObjects(String key, String typeName) {
        List<Object[]> out = new ArrayList<>();
        Class<?> required = null;
        try {
            required = Class.forName(typeName);
        } catch (Throwable t) {
            System.out.println("[loader] entrypoint type not found: " + typeName + " (" + t + ")");
        }
        for (Map.Entry<String, Map<String, List<String>>> mod : EXTRA_ENTRYPOINTS.entrySet()) {
            List<String> names = mod.getValue().get(key);
            if (names == null || names.isEmpty()) {
                continue;
            }
            for (String name : names) {
                Object instance = createExtraEntrypoint(mod.getKey(), name, required);
                if (instance != null) {
                    out.add(new Object[]{
                            mod.getKey(),
                            VERSIONS.getOrDefault(mod.getKey(), "0"),
                            instance
                    });
                }
            }
        }
        if (!out.isEmpty()) {
            System.out.println("[loader] entrypoint " + key + " -> " + out.size()
                    + " instance(s) for " + typeName);
        }
        return out;
    }

    private static Object createExtraEntrypoint(String id, String declaration, Class<?> required) {
        String className = declaration;
        String methodName = null;
        int sep = declaration.indexOf("::");
        if (sep >= 0) {
            className = declaration.substring(0, sep);
            methodName = declaration.substring(sep + 2);
        }
        URLClassLoader loader = LOADERS.get(id);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try {
            if (loader == null) {
                loader = new URLClassLoader(new URL[0], ClassLoader.getSystemClassLoader());
            }
            Thread.currentThread().setContextClassLoader(loader);
            Class<?> cls = Class.forName(className, true, loader);
            Object value;
            if (methodName == null) {
                value = cls.getDeclaredConstructor().newInstance();
            } else {
                Method method = cls.getMethod(methodName);
                method.setAccessible(true);
                Object receiver = Modifier.isStatic(method.getModifiers())
                        ? null : cls.getDeclaredConstructor().newInstance();
                value = method.invoke(receiver);
            }
            if (value == null) {
                System.out.println("[loader] entrypoint " + id + " " + declaration + " returned null");
                return null;
            }
            if (required != null && !required.isInstance(value)) {
                System.out.println("[loader] entrypoint " + id + " " + declaration
                        + " is not " + required.getName() + " (loaded by "
                        + value.getClass().getClassLoader() + ")");
                return null;
            }
            System.out.println("[loader] entrypoint " + id + " " + declaration + " ready");
            return value;
        } catch (Throwable t) {
            System.out.println("[loader] entrypoint " + id + " " + declaration + " failed: " + t);
            return null;
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static List<String> entrypoints(String json) {
        // Fabric 模组可以是纯客户端模组：入口不在 main，而在 client。
        // Sodium 就是这种形态；先 main、再 client，避免把 client 数组
        // 当成别的字段误读。
        List<String> main = entrypointArray(json, "\"main\"");
        if (!main.isEmpty()) {
            return main;
        }
        return entrypointArray(json, "\"client\"");
    }

    private static List<String> entrypointArray(String json, String key) {
        // 不能只 indexOf("\"client\"")：fabric.mod.json 的 "environment": "client"
        // 也是同一个字符串，后面紧跟的 '[' 往往是 mixins 数组，会被误当成入口。
        int from = 0;
        while (true) {
            int i = json.indexOf(key, from);
            if (i < 0) {
                return List.of();
            }
            from = i + key.length();
            int p = from;
            while (p < json.length() && Character.isWhitespace(json.charAt(p))) {
                p++;
            }
            if (p >= json.length() || json.charAt(p) != ':') {
                continue;                            // 这是值，不是键
            }
            p++;
            while (p < json.length() && Character.isWhitespace(json.charAt(p))) {
                p++;
            }
            if (p >= json.length() || json.charAt(p) != '[') {
                continue;
            }
            int lb = p;
            int rb = json.indexOf(']', lb);
            if (rb < 0) {
                return List.of();
            }
            List<String> out = new ArrayList<>();
            for (String part : json.substring(lb + 1, rb).split(",")) {
                String s = part.trim();
                if (s.length() > 2 && s.startsWith("\"") && s.endsWith("\"")) {
                    out.add(s.substring(1, s.length() - 1));
                }
            }
            return out;
        }
    }

    /** 解析 mcbridge:mixins 数组，每条是 {target, method, desc, handler}。 */
    private static List<String[]> mixinSpecs(String json) {
        int i = json.indexOf("\"mcbridge:mixins\"");
        if (i < 0) {
            return List.of();
        }
        int lb = json.indexOf('[', i);
        if (lb < 0) {
            return List.of();
        }
        int rb = json.indexOf(']', lb);
        if (rb < 0) {
            return List.of();
        }
        List<String[]> out = new ArrayList<>();
        for (String part : json.substring(lb + 1, rb).split("}")) {
            String obj = part.replace("{", "");
            String target = scalar(obj, "target");
            String method = scalar(obj, "method");
            String desc = scalar(obj, "desc");
            String handler = scalar(obj, "handler");
            String at = scalar(obj, "at");
            if (target != null && method != null && desc != null && handler != null) {
                out.add(new String[]{target, method, desc, handler,
                        at == null ? "HEAD" : at});
            }
        }
        return out;
    }
}

