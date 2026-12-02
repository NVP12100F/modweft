package mcbridge;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 实验驱动器。
 *
 * 这里刻意只通过反射访问 shared 层的类。原因是：Driver 由应用类加载器加载，
 * 而 shared 层必须由 GameClassLoader 定义一份。如果 Driver 直接引用 shared 类型，
 * 应用类加载器会自己定义一份，于是同一个类在进程里存在两份，
 * 静态状态分裂——这恰好是这套架构最需要避免的失败模式。
 *
 * 两种模式：
 *   默认     两阶段（先全部 attach，再全部 init）
 *   naive    一步式（每个加载器 attach 完立刻 init），用于演示补丁静默丢失
 */
public final class Driver {

    private static int passed = 0;
    private static int failed = 0;

    private Driver() {
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args.length > 0 ? args[0] : ".").toAbsolutePath();
        Path out = root.resolve("out");
        boolean naive = args.length > 1 && "naive".equalsIgnoreCase(args[1]);

        URL sharedUrl = out.resolve("shared").toUri().toURL();
        URL loaderAUrl = out.resolve("loaderA").toUri().toURL();
        URL modaUrl = out.resolve("moda").toUri().toURL();
        URL loaderBUrl = out.resolve("loaderB").toUri().toURL();
        URL modbUrl = out.resolve("modb").toUri().toURL();
        URL loaderCUrl = out.resolve("loaderC").toUri().toURL();
        URL modcUrl = out.resolve("modc").toUri().toURL();

        URLClassLoader platform = new URLClassLoader(
                new URL[]{sharedUrl}, ClassLoader.getPlatformClassLoader());
        ClassLoader gameLoader = makeGameLoader(platform, sharedUrl, out.resolve("shared"));

        if (naive) {
            runNaive(platform, gameLoader,
                    new URL[]{loaderAUrl, modaUrl}, "mcbridge.loaderA.ALoader", "Forge",
                    new URL[]{loaderBUrl, modbUrl}, "mcbridge.loaderB.BLoader", "Fabric",
                    new URL[]{loaderCUrl, modcUrl}, "mcbridge.loaderC.CLoader", "NeoForge");
            return;
        }

        System.out.println("进程内多加载器共存实验（两阶段）");
        System.out.println("构建目录: " + out);
        System.out.println();

        System.out.println("[1] 阶段一：三方各自挂载转换器（此时不碰任何游戏类）");
        URLClassLoader modA = attach("mcbridge.loaderA.ALoader", new URL[]{loaderAUrl, modaUrl}, gameLoader);
        System.out.println("    Forge 转换器已挂载");
        URLClassLoader modB = attach("mcbridge.loaderB.BLoader", new URL[]{loaderBUrl, modbUrl}, gameLoader);
        System.out.println("    Fabric 转换器已挂载");
        URLClassLoader modC = attach("mcbridge.loaderC.CLoader", new URL[]{loaderCUrl, modcUrl}, gameLoader);
        System.out.println("    NeoForge 转换器已挂载");
        System.out.println();

        System.out.println("[2] 阶段二：初始化模组，游戏类在此刻才被定义");
        init("mcbridge.loaderA.ALoader", modA);
        System.out.println("    Forge 模组已初始化");
        init("mcbridge.loaderB.BLoader", modB);
        System.out.println("    Fabric 模组已初始化");
        init("mcbridge.loaderC.CLoader", modC);
        System.out.println("    NeoForge 模组已初始化");
        System.out.println();

        System.out.println("[3] 验证共享游戏类只有一份");
        Class<?> gameA = Class.forName("mcbridge.shared.Game", true, modA);
        Class<?> gameB = Class.forName("mcbridge.shared.Game", true, modB);
        Class<?> gameC = Class.forName("mcbridge.shared.Game", true, modC);
        check("三方看到的是同一个 Class 对象",
                gameA == gameB && gameB == gameC,
                gameA.getName() + "@" + Integer.toHexString(System.identityHashCode(gameA)));

        // 平台层的 URL 里也有 shared 目录，所以它能绕过 GameClassLoader 自己定义一份。
        // 这是这套架构里最容易踩的坑：任何人从平台层拿 Game，都会拿到分裂的静态状态。
        Class<?> platformGame = Class.forName("mcbridge.shared.Game", true, platform);
        check("平台层绕过 GameClassLoader 会造出第二份 Game（此陷阱已验证存在）",
                platformGame != gameA,
                "这正是所有代码都必须走 gameLoader 的原因");

        Object game = gameA.getMethod("get").invoke(null);
        List<?> registry = (List<?>) gameA.getMethod("registry").invoke(game);
        check("三家模组写进同一份注册表", registry.size() == 3, String.valueOf(registry));

        System.out.println();
        System.out.println("[4] 验证命名空间隔离");
        check("B 加载不到 A 的模组类", cannotLoad(modB, "mcbridge.moda.ForgeLikeMod"), "");
        check("A 加载不到 B 的模组类", cannotLoad(modA, "mcbridge.modb.FabricLikeMod"), "");
        check("C 加载不到 A 的模组类", cannotLoad(modC, "mcbridge.moda.ForgeLikeMod"), "");
        check("A 自己的模组类可正常加载", canLoad(modA, "mcbridge.moda.ForgeLikeMod"), "");

        System.out.println();
        System.out.println("[5] 验证转换链没有互相顶掉");
        Class<?> chainType = Class.forName("mcbridge.shared.TransformerChain", true, platform);
        Object chain = chainType.getMethod("get").invoke(null);
        int size = (Integer) chainType.getMethod("size").invoke(chain);
        check("链上同时挂着三方", size == 3, "size=" + size);

        List<?> owners = (List<?>) chainType.getMethod("owners").invoke(chain);
        check("挂载顺序是 Forge/Fabric/NeoForge",
                owners.equals(List.of("Forge", "Fabric", "NeoForge")), String.valueOf(owners));

        List<?> events = (List<?>) chainType.getMethod("events").invoke(chain);
        check("同一份 Game 字节码被三方依次处理", events.size() == 3, String.valueOf(events));

        System.out.println();
        System.out.println("[6] 转换器实际作用记录");
        for (Object event : events) {
            System.out.println("    " + event);
        }

        runBridge(platform, gameLoader, out);

        runMapping(platform, gameLoader, out);

        runMixin(platform, gameLoader, out);

        runInject(platform, gameLoader, out);

        runLifecycle(platform, gameLoader, out);

        System.out.println();
        System.out.println("结果: " + passed + " 项通过, " + failed + " 项失败");
        if (failed > 0) {
            throw new IllegalStateException("存在失败项");
        }
    }

    /** 反面演示：每个加载器挂上转换器就立刻初始化模组。 */
    private static void runNaive(
            URLClassLoader platform, ClassLoader gameLoader,
            URL[] urlsA, String entryA, String nameA,
            URL[] urlsB, String entryB, String nameB,
            URL[] urlsC, String entryC, String nameC) throws Exception {

        System.out.println("进程内多加载器共存实验（一步式启动）");
        System.out.println();
        System.out.println("【反面演示】每个加载器挂完转换器就立刻初始化模组");

        attach(entryA, urlsA, gameLoader);
        init(entryA, new URLClassLoader(urlsA, gameLoader));
        System.out.println("    " + nameA + " attach + init 完成");

        attach(entryB, urlsB, gameLoader);
        init(entryB, new URLClassLoader(urlsB, gameLoader));
        System.out.println("    " + nameB + " attach + init 完成");

        attach(entryC, urlsC, gameLoader);
        init(entryC, new URLClassLoader(urlsC, gameLoader));
        System.out.println("    " + nameC + " attach + init 完成");

        Class<?> chainType = Class.forName("mcbridge.shared.TransformerChain", true, platform);
        Object chain = chainType.getMethod("get").invoke(null);
        int size = (Integer) chainType.getMethod("size").invoke(chain);
        List<?> owners = (List<?>) chainType.getMethod("owners").invoke(chain);
        List<?> events = (List<?>) chainType.getMethod("events").invoke(chain);

        System.out.println();
        System.out.println("结果:");
        System.out.println("    链上共挂载 " + size + " 个转换器: " + owners);
        System.out.println("    实际处理过 Game 字节码的: " + events.size() + " 个");
        for (Object event : events) {
            System.out.println("      " + event);
        }

        List<String> lost = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object event : events) {
            for (Object owner : owners) {
                if (String.valueOf(event).startsWith(owner + " ")) {
                    seen.add(String.valueOf(owner));
                }
            }
        }
        for (Object owner : owners) {
            if (!seen.contains(String.valueOf(owner))) {
                lost.add(String.valueOf(owner));
            }
        }
        System.out.println("    静默丢失: " + lost);
        System.out.println();
        System.out.println("这就是必须先完成所有转换器注册、再加载游戏类的原因。");
        System.out.println("真实世界的对应现象: 后初始化的加载器 mixin 全部静默失效，");
        System.out.println("表现为模组装上了但游戏里完全没有效果，且日志里看不到报错。");
    }

    /**
     * 实验 7：把真实 jar 里的 fabric.mod.json 桥接成宿主元数据，
     * 再让宿主的 common setup 事件把 Fabric 模组的 onInitialize 调起来。
     *
     * 这一步是 Connector 真正的工作量所在：不是让类能加载，而是让
     * 两套完全不同的生命周期语义对齐。
     */
    @SuppressWarnings("unchecked")
    private static void runBridge(URLClassLoader platform, ClassLoader gameLoader, Path out) throws Exception {
        System.out.println();
        System.out.println("[7] Fabric 元数据桥接与生命周期挂载");

        Class<?> fmjType = Class.forName("mcbridge.shared.bridge.FabricModJson", true, platform);
        Class<?> bridgeType = Class.forName("mcbridge.shared.bridge.MetadataBridge", true, platform);
        Class<?> descType = Class.forName("mcbridge.shared.bridge.ModDescriptor", true, platform);
        Class<?> containerType = Class.forName("mcbridge.shared.host.HostModContainer", true, platform);
        Class<?> lifecycleType = Class.forName("mcbridge.shared.host.HostLifecycle", true, platform);
        // 必须走 gameLoader，不能用 platform：platform 的 URL 里也有 shared 目录，
        // 它会自己定义一份 Game，那就变成两份静态状态了。
        Class<?> gameType = Class.forName("mcbridge.shared.Game", true, gameLoader);

        Path demoJar = out.resolve("jars/fabric-demo-1.0.3.jar");
        Path cleanJar = out.resolve("jars/fabric-clean-0.4.2.jar");
        if (!demoJar.toFile().exists() || !cleanJar.toFile().exists()) {
            check("演示 jar 已生成", false, "缺少 " + demoJar + " 或 " + cleanJar);
            return;
        }

        Object demoDesc = describeJar(demoJar, fmjType, bridgeType);
        Object cleanDesc = describeJar(cleanJar, fmjType, bridgeType);

        System.out.println("  从 jar 读到的原始元数据:");
        System.out.println("    " + demoJar.getFileName() + " -> " + descType.getMethod("toString").invoke(demoDesc));
        System.out.println("    " + cleanJar.getFileName() + " -> " + descType.getMethod("toString").invoke(cleanDesc));

        check("解析出 modid 与版本",
                "fabric_demo".equals(descType.getField("modId").get(demoDesc))
                        && "1.0.3".equals(descType.getField("version").get(demoDesc)),
                String.valueOf(descType.getField("modId").get(demoDesc)));

        java.util.Map<String, List<String>> eps =
                (java.util.Map<String, List<String>>) descType.getField("entrypoints").get(demoDesc);
        check("解析出 entrypoints.main",
                eps.containsKey("main") && eps.get("main").contains("mcbridge.modfabric.FabricDemoMod"),
                String.valueOf(eps));

        String toml = (String) bridgeType.getMethod("toHostModsToml", descType).invoke(null, demoDesc);
        check("生成了宿主可读的 mods.toml",
                toml.contains("modId=\"fabric_demo\"") && toml.contains("[[mods]]"), "");
        System.out.println("  转换后的宿主元数据:");
        for (String line : toml.split("\n")) {
            System.out.println("    | " + line);
        }

        Set<String> provided = Set.of("minecraft");
        List<?> demoIssues = (List<?>) bridgeType
                .getMethod("validate", descType, Set.class).invoke(null, demoDesc, provided);
        List<?> cleanIssues = (List<?>) bridgeType
                .getMethod("validate", descType, Set.class).invoke(null, cleanDesc, provided);

        System.out.println("  依赖体检:");
        System.out.println("    fabric_demo:");
        for (Object issue : demoIssues) {
            System.out.println("      " + issue);
        }
        System.out.println("    fabric_clean:");
        for (Object issue : cleanIssues) {
            System.out.println("      " + issue);
        }

        check("缺 fabric-api 被识别为 error", hasIssue(demoIssues, "fabric-api"), String.valueOf(demoIssues));
        check("无 fabric-api 依赖的模组不报 error", !hasIssue(cleanIssues, "fabric-api"), String.valueOf(cleanIssues));

        Object lifecycle = lifecycleType.getConstructor().newInstance();
        ClassLoader demoLoader = new URLClassLoader(new URL[]{demoJar.toUri().toURL()}, gameLoader);
        ClassLoader cleanLoader = new URLClassLoader(new URL[]{cleanJar.toUri().toURL()}, gameLoader);

        Object demoContainer = containerType.getConstructor(descType, ClassLoader.class)
                .newInstance(demoDesc, demoLoader);
        Object cleanContainer = containerType.getConstructor(descType, ClassLoader.class)
                .newInstance(cleanDesc, cleanLoader);
        lifecycleType.getMethod("register", containerType).invoke(lifecycle, demoContainer);
        lifecycleType.getMethod("register", containerType).invoke(lifecycle, cleanContainer);

        Object game = gameType.getMethod("get").invoke(null);
        int before = ((List<?>) gameType.getMethod("registry").invoke(game)).size();

        System.out.println("  触发宿主 commonSetup 事件 ...");
        lifecycleType.getMethod("fireCommonSetup").invoke(lifecycle);

        List<?> registry = (List<?>) gameType.getMethod("registry").invoke(game);
        int added = registry.size() - before;

        check("两个 Fabric 模组都被宿主生命周期调到", added == 2, "新增 " + added + " 条");
        check("fabric_demo 的 onInitialize 真的执行了", contains(registry, "fabric_demo"),
                String.valueOf(registry));
        check("fabric_clean 的 onInitialize 真的执行了", contains(registry, "fabric_clean"),
                String.valueOf(registry));

        System.out.println("  共享注册表当前内容:");
        for (Object item : registry) {
            System.out.println("    " + item);
        }
    }

    /**
     * 实验 8：映射桥接。
     *
     * 前 7 个实验解决的是"类能不能被同一份加载器看见、元数据能不能翻译、
     * 生命周期能不能对上"。但只要模组自己的字节码里还写着 net/minecraft/class_310，
     * 它就一步都跑不动——宿主里根本没有这个类。
     *
     * 这一层要证明的是：重映射必须分三段（类名 / 成员名 / 描述符），
     * 少任何一段，报错位置都不一样，而且报错信息会把人往错误方向带。
     */
    private static void runMapping(URLClassLoader platform, ClassLoader gameLoader, Path out) throws Exception {
        System.out.println();
        System.out.println("[8] 映射桥接：intermediary 名字的模组跑在 official 名字的宿主上");

        Path tinyFile = out.resolve("intermediary.tiny");
        Path modClassFile = out.resolve("intermod/mcbridge/inter/IntermediaryMod.class");
        if (!Files.exists(tinyFile) || !Files.exists(modClassFile)) {
            check("映射实验产物齐全", false, "缺少 " + tinyFile + " 或 " + modClassFile);
            return;
        }

        String tiny = new String(Files.readAllBytes(tinyFile), StandardCharsets.UTF_8);

        // bridgemap 模块自己构成一层命名空间，parent 是 gameLoader，
        // 这样它实现的 ClassTransformer 才是链上认的那一份。
        URLClassLoader mapLoader = new URLClassLoader(
                new URL[]{out.resolve("bridgemap").toUri().toURL()}, gameLoader);

        Class<?> mappingsType = Class.forName("mcbridge.bridgemap.Mappings", true, mapLoader);
        Class<?> remapperType = Class.forName("mcbridge.bridgemap.Remapper", true, mapLoader);

        Object mappings = mappingsType.getMethod("fromTiny", String.class).invoke(null, tiny);
        System.out.println("  映射表: " + mappingsType.getMethod("toString").invoke(mappings));

        check("解析出 1 个类映射",
                ((Integer) mappingsType.getMethod("classCount").invoke(mappings)) == 1, "");
        check("解析出 2 个方法映射（一个描述符带类名、一个纯基本类型）",
                ((Integer) mappingsType.getMethod("methodCount").invoke(mappings)) == 2, "");
        check("解析出 1 个字段映射",
                ((Integer) mappingsType.getMethod("fieldCount").invoke(mappings)) == 1, "");

        Object remapper = remapperType.getConstructor(mappingsType).newInstance(mappings);

        Class<?> chainType = Class.forName("mcbridge.shared.TransformerChain", true, platform);
        Object chain = chainType.getMethod("get").invoke(null);
        Class<?> transformerType = Class.forName("mcbridge.shared.ClassTransformer", true, platform);
        chainType.getMethod("add", String.class, transformerType).invoke(chain, "Mapping", remapper);

        Class<?> gclType = Class.forName("mcbridge.shared.GameClassLoader", true, platform);
        Path sharedDir = out.resolve("shared");
        URL sharedUrl = sharedDir.toUri().toURL();
        URL hostUrl = out.resolve("hostmc").toUri().toURL();
        URL modUrl = out.resolve("intermod").toUri().toURL();

        // 注意 interstub 不在任何 URL 里——这是实验前提。
        // 运行时只有宿主那份 official 名字的类，intermediary 名字根本不存在，
        // 和真实 Fabric 模组丢进 NeoForge 时的处境一模一样。
        URL[] runtimeUrls = {sharedUrl, hostUrl, modUrl};
        String modClass = "mcbridge.inter.IntermediaryMod";

        String[] labels = {"完全不映射", "只映射类名", "类名+成员名", "三层全开"};
        boolean[][] layers = {
                {false, false, false},
                {true, false, false},
                {true, true, false},
                {true, true, true},
        };

        System.out.println("  入口 A：init() —— 描述符是 ()Lnet/minecraft/class_310;，里面带类名");
        Throwable[] causes = new Throwable[4];
        String[] results = new String[4];

        for (int i = 0; i < layers.length; i++) {
            remapperType.getMethod("setLayers", boolean.class, boolean.class, boolean.class)
                    .invoke(remapper, layers[i][0], layers[i][1], layers[i][2]);

            // 每轮都换一个全新的加载器：类一旦被定义就不能重来。
            URLClassLoader loader = newRound(gclType, runtimeUrls, platform, sharedDir, modClass);
            causes[i] = runMethod(loader, modClass, "init");
            results[i] = describe(loader, modClass, causes[i]);
            System.out.println("    " + (i + 1) + ") " + labels[i] + " -> " + results[i]);
        }

        check("不映射：NoClassDefFoundError（invokestatic 指向运行时不存在的类）",
                causes[0] instanceof NoClassDefFoundError, results[0]);
        check("只映射类名：仍是 NoClassDefFoundError —— 描述符里残留的 class_310 在方法查找前就先炸",
                causes[1] instanceof NoClassDefFoundError, results[1]);
        check("类名+成员：仍是 NoClassDefFoundError —— 签名里那半个类名就是最后一层",
                causes[2] instanceof NoClassDefFoundError, results[2]);
        check("三层全开：模组真的调到了宿主方法",
                causes[3] == null && "mc=ok hunger=20".equals(results[3]), results[3]);

        System.out.println("  入口 B：CleanMod.init() —— 只引用一个 ()I 的 intermediary 方法，不把它当类型用");
        boolean[][] cleanLayers = {{true, false, false}, {true, true, false}};
        String[] cleanLabels = {"只映射类名", "类名+成员名"};
        Throwable[] cleanCauses = new Throwable[2];
        String[] cleanResults = new String[2];
        String cleanClass = "mcbridge.inter.CleanMod";

        for (int i = 0; i < cleanLayers.length; i++) {
            remapperType.getMethod("setLayers", boolean.class, boolean.class, boolean.class)
                    .invoke(remapper, cleanLayers[i][0], cleanLayers[i][1], cleanLayers[i][2]);
            URLClassLoader loader = newRound(gclType, runtimeUrls, platform, sharedDir, cleanClass);
            cleanCauses[i] = runMethod(loader, cleanClass, "init");
            cleanResults[i] = describe(loader, cleanClass, cleanCauses[i]);
            System.out.println("    " + (i + 1) + ") " + cleanLabels[i] + " -> " + cleanResults[i]);
        }

        check("描述符干净时：只映射类名会准确报 NoSuchMethodError（成员名没翻）",
                cleanCauses[0] instanceof NoSuchMethodError, cleanResults[0]);
        check("描述符干净时：类名+成员就通了",
                cleanCauses[1] == null && "clean=20".equals(cleanResults[1]), cleanResults[1]);

        // 入口 B 中途把层关掉过，复核前先恢复全开
        remapperType.getMethod("setLayers", boolean.class, boolean.class, boolean.class)
                .invoke(remapper, true, true, true);

        // 字节级复核：不靠"它跑通了"这种间接证据，直接看输出里还有没有旧名字。
        // 三个名字的长度都被安排过（类名变长、方法名变短、字段名变长），
        // 所以这一步同时证明常量池重建是对的，不是原地覆盖。
        byte[] raw = Files.readAllBytes(modClassFile);
        byte[] remapped = (byte[]) remapperType
                .getMethod("transform", String.class, byte[].class)
                .invoke(remapper, modClass, raw);

        if (remapped == null) {
            check("重映射产出了新字节码", false, "transform 返回 null");
        } else {
            check("输出里旧名字全部消失",
                    !containsBytes(remapped, "class_310")
                            && !containsBytes(remapped, "method_1551")
                            && !containsBytes(remapped, "field_1724"), "");
            check("输出里新名字全部就位",
                    containsBytes(remapped, "net/minecraft/client/Minecraft")
                            && containsBytes(remapped, "runTick")
                            && containsBytes(remapped, "hungerLevel"), "");
            check("常量池重建后长度变化（类名 22->30 / 方法名 11->7 / 字段名 10->11）",
                    remapped.length != raw.length,
                    raw.length + " -> " + remapped.length + " bytes");
        }

        int size = ((Integer) chainType.getMethod("size").invoke(chain));
        check("映射层挂在同一条链上（现在共 4 个转换器）", size == 4, "size=" + size);

        System.out.println();
        System.out.println("  重映射不是一层：类名、成员名、描述符，三处里任何一处没翻，");
        System.out.println("  报出来的都是 NoClassDefFoundError / NoSuchMethodError，而且指向的位置各不相同。");
    }

    /** 造一个全新的"只看到宿主 + 模组"的加载器，并把模组类路由到转换链上。 */
    private static URLClassLoader newRound(
            Class<?> gclType, URL[] urls, ClassLoader parent, Path sharedDir, String modClass)
            throws Exception {
        URLClassLoader loader = (URLClassLoader) gclType
                .getConstructor(URL[].class, ClassLoader.class, Path.class)
                .newInstance(urls, parent, sharedDir);
        gclType.getMethod("routeThroughChain", String.class).invoke(loader, modClass);
        return loader;
    }

    /** 调模组的一个静态入口，把反射包装剥掉，返回它真正抛出的东西。 */
    private static Throwable runMethod(ClassLoader loader, String className, String methodName) {
        try {
            loader.loadClass(className).getMethod(methodName).invoke(null);
            return null;
        } catch (InvocationTargetException e) {
            return e.getCause();
        } catch (Throwable e) {
            return e;
        }
    }

    /** 成功就读模组写下的 result，失败就给出异常类型和消息。 */
    private static String describe(ClassLoader loader, String className, Throwable cause) throws Exception {
        if (cause != null) {
            return "(" + cause.getClass().getSimpleName() + ") " + cause.getMessage();
        }
        return String.valueOf(loader.loadClass(className).getField("result").get(null));
    }

    /** 在字节流里找一段 ASCII，用来直接核对常量池内容。 */
    private static boolean containsBytes(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + n.length <= haystack.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * 实验 9：Mixin 全局单例。
     *
     * MixinEnvironment 是进程级的，只能有一个"生效的服务"。两家加载器各调一次
     * MixinBootstrap.init()，后调的把前调的直接顶掉——不报错、不排队、不合并。
     *
     * 更阴的是第二种形态：就算强行把两个 service 都挂在链上，第一个把注入点改过之后，
     * 第二个再来找那个注入点时已经找不到了。真实 Mixin 在注入点匹配不上时是
     * **安静地跳过**，不抛异常也不打日志。
     *
     * 正解只有一个：init 只调一次，把所有 mixin 声明登记到同一张表里统一处理。
     */
    private static void runMixin(URLClassLoader platform, ClassLoader gameLoader, Path out) throws Exception {
        System.out.println();
        System.out.println("[9] Mixin 全局单例：为什么两家不能各调一次 init()");

        URLClassLoader mx = new URLClassLoader(
                new URL[]{out.resolve("mixinsim").toUri().toURL(),
                        out.resolve("bridgemap").toUri().toURL()},
                gameLoader);

        Class<?> bootstrapType = Class.forName("mcbridge.mixinsim.MixinBootstrap", true, mx);
        Class<?> serviceType = Class.forName("mcbridge.mixinsim.MixinService", true, mx);
        Class<?> declType = Class.forName("mcbridge.mixinsim.MixinDeclaration", true, mx);
        Class<?> kindType = Class.forName("mcbridge.mixinsim.MixinDeclaration$Kind", true, mx);
        Class<?> naiveType = Class.forName("mcbridge.mixinsim.NaiveMixinService", true, mx);
        Class<?> unifiedType = Class.forName("mcbridge.mixinsim.UnifiedMixinService", true, mx);
        Class<?> adapterType = Class.forName("mcbridge.mixinsim.MixinServiceAdapter", true, mx);
        Class<?> chainType = Class.forName("mcbridge.shared.TransformerChain", true, platform);
        Class<?> transformerType = Class.forName("mcbridge.shared.ClassTransformer", true, platform);
        Class<?> gclType = Class.forName("mcbridge.shared.GameClassLoader", true, platform);

        Object chain = chainType.getMethod("get").invoke(null);
        Object injectKind = kindType.getEnumConstants()[0];
        Object redirectKind = kindType.getEnumConstants()[1];

        var declCtor = declType.getConstructor(
                String.class, kindType, String.class, String.class, String.class, int.class);
        String game = "mcbridge.shared.Game";
        Path sharedDir = out.resolve("shared");
        URL sharedUrl = sharedDir.toUri().toURL();

        // priority 语义和真实 Mixin 一致：数值小的先应用
        Object declForge = declCtor.newInstance("Forge", injectKind, game, "stamp", "Forge", 100);
        Object declFabric = declCtor.newInstance("Fabric", injectKind, game, "stamp", "Fabric", 200);
        Object declNeo = declCtor.newInstance("NeoForge", injectKind, game, "stamp", "NeoForge", 300);

        // 把 MixinBootstrap 那个槽接到转换链上（这个桥本身无状态，跟随槽）
        Object bridge = adapterType.getConstructor().newInstance();
        chainType.getMethod("add", String.class, transformerType).invoke(chain, "MixinBridge", bridge);

        // ---- 9.1 反面：两家各调一次 init() ----
        System.out.println();
        System.out.println("  9.1 反面：两家各调一次 MixinBootstrap.init()");
        Object naiveForge = naiveType.getConstructor(declType).newInstance(declForge);
        Object naiveFabric = naiveType.getConstructor(declType).newInstance(declFabric);
        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "Forge", naiveForge);
        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "Fabric", naiveFabric);

        List<?> initLog = (List<?>) bootstrapType.getMethod("initLog").invoke(null);
        System.out.println("    init 调用顺序: " + initLog);

        String stamp1 = readStamp(newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game));
        System.out.println("    stamp = " + stamp1);
        check("init() 被调了两次", initLog.size() == 2, String.valueOf(initLog));
        check("后 init 的那家独占，先来的静默消失", "base|Fabric".equals(stamp1), stamp1);

        // ---- 9.2 反面：两个 service 都挂在链上 ----
        System.out.println();
        System.out.println("  9.2 反面：两个 service 都挂在链上，但第二个找不到注入点");
        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "Forge", naiveForge);
        Object fixedFabric = adapterType.getConstructor(serviceType).newInstance(naiveFabric);
        chainType.getMethod("add", String.class, transformerType)
                .invoke(chain, "MixinFixedFabric", fixedFabric);

        String stamp2 = readStamp(newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game));
        System.out.println("    stamp = " + stamp2);
        check("第二个 service 在前一个改过的字节码上找不到 base，静默跳过",
                "base|Forge".equals(stamp2), stamp2);

        // ---- 9.3 正解：统一 service ----
        System.out.println();
        System.out.println("  9.3 正解：一个 service、多方注册，init 只调一次");
        Object unified = unifiedType.getConstructor().newInstance();
        unifiedType.getMethod("register", declType).invoke(unified, declForge);
        unifiedType.getMethod("register", declType).invoke(unified, declFabric);
        unifiedType.getMethod("register", declType).invoke(unified, declNeo);
        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "Unified", unified);

        String stamp3 = readStamp(newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game));
        System.out.println("    stamp = " + stamp3);
        check("三家补丁全部生效，且按 priority 排序",
                "base|Forge|Fabric|NeoForge".equals(stamp3), stamp3);

        // ---- 9.4 冲突：同点两个 REDIRECT ----
        System.out.println();
        System.out.println("  9.4 冲突：同一个注入点上两个 REDIRECT");
        Object unified2 = unifiedType.getConstructor().newInstance();
        Object redirectA = declCtor.newInstance("ModA", redirectKind, game, "stamp", "redirect-by-A", 100);
        Object redirectB = declCtor.newInstance("ModB", redirectKind, game, "stamp", "redirect-by-B", 200);
        unifiedType.getMethod("register", declType).invoke(unified2, redirectA);
        unifiedType.getMethod("register", declType).invoke(unified2, redirectB);

        List<?> conflicts = (List<?>) unifiedType.getMethod("conflicts").invoke(unified2);
        for (Object c : conflicts) {
            System.out.println("    冲突: " + c);
        }
        check("第二个 REDIRECT 在注册时就被识别为冲突",
                conflicts.size() == 1, String.valueOf(conflicts));

        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "ConflictTest", unified2);
        String stamp4 = readStamp(newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game));
        System.out.println("    stamp = " + stamp4);
        check("冲突时只有先注册的那个生效", "redirect-by-A".equals(stamp4), stamp4);

        // ---- 9.5 优先级 ----
        System.out.println();
        System.out.println("  9.5 优先级：两个 INJECT 抢同一点，注册顺序不决定执行顺序");
        Object unified3 = unifiedType.getConstructor().newInstance();
        Object late = declCtor.newInstance("Late", injectKind, game, "stamp", "late", 1000);
        Object early = declCtor.newInstance("Early", injectKind, game, "stamp", "early", 100);
        unifiedType.getMethod("register", declType).invoke(unified3, late);
        unifiedType.getMethod("register", declType).invoke(unified3, early);

        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "PriorityTest", unified3);
        String stamp5 = readStamp(newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game));
        System.out.println("    先注册 priority=1000 再注册 priority=100 -> stamp = " + stamp5);
        check("按 priority 升序执行，与注册顺序无关", "base|early|late".equals(stamp5), stamp5);

        System.out.println();
        System.out.println("  真实世界对应：两家各调一次 MixinBootstrap.init()，后跑的那家独占");
        System.out.println("  尚未加载的游戏类；先跑那家的 mixin 再也收不到任何字节码，日志还很干净。");
    }

    /** 读 Game.stamp()，注入结果全从这里体现。 */
    private static String readStamp(ClassLoader loader) throws Exception {
        Class<?> gameType = Class.forName("mcbridge.shared.Game", true, loader);
        Object instance = gameType.getMethod("get").invoke(null);
        return (String) gameType.getMethod("stamp").invoke(instance);
    }

    /**
     * 实验 10：真字节码注入。
     *
     * 前面实验 9 的"注入"其实是换常量——能看出谁生效、按什么顺序，但不是真指令。
     * 这一组往方法 HEAD 真的插两条指令：
     *
     *   ldc_w        "injected-by-XXX"
     *   invokestatic Game.record(Ljava/lang/String;)V
     *
     * 检验标准也因此更硬：**返回值一点都不能变，但副作用必须出现**。
     * 常量被换会让返回值变，指令被插则是返回值不变、多了一条记录。
     */
    private static void runInject(URLClassLoader platform, ClassLoader gameLoader, Path out) throws Exception {
        System.out.println();
        System.out.println("[10] 真字节码注入：不换常量，真的往方法里插指令");

        URLClassLoader mx = new URLClassLoader(
                new URL[]{out.resolve("mixinsim").toUri().toURL(),
                        out.resolve("bridgemap").toUri().toURL()},
                gameLoader);

        Class<?> bootstrapType = Class.forName("mcbridge.mixinsim.MixinBootstrap", true, mx);
        Class<?> serviceType = Class.forName("mcbridge.mixinsim.MixinService", true, mx);
        Class<?> unifiedType = Class.forName("mcbridge.mixinsim.UnifiedMixinService", true, mx);
        Class<?> injectorType = Class.forName("mcbridge.mixinsim.BytecodeInjector", true, mx);
        Class<?> chainType = Class.forName("mcbridge.shared.TransformerChain", true, platform);
        Class<?> transformerType = Class.forName("mcbridge.shared.ClassTransformer", true, platform);
        Class<?> gclType = Class.forName("mcbridge.shared.GameClassLoader", true, platform);

        Object chain = chainType.getMethod("get").invoke(null);
        String game = "mcbridge.shared.Game";
        Path sharedDir = out.resolve("shared");
        URL sharedUrl = sharedDir.toUri().toURL();

        // 把 9.5 留在槽里的补丁清掉，后面只看注入本身
        Object empty = unifiedType.getConstructor().newInstance();
        bootstrapType.getMethod("init", String.class, serviceType).invoke(null, "Empty", empty);

        System.out.println();
        System.out.println("  10.1 基线：注入之前");
        ClassLoader baseLoader = newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game);
        String baseStamp = readStamp(baseLoader);
        List<?> baseInjections = readInjections(baseLoader);
        System.out.println("    stamp = " + baseStamp + "   injections = " + baseInjections);
        check("注入前没有任何注入记录", baseInjections.isEmpty(), String.valueOf(baseInjections));

        Object injector = injectorType.getConstructor(String.class).newInstance(game);
        injectorType.getMethod("plan", String.class, String.class, String.class)
                .invoke(injector, "stamp", "()Ljava/lang/String;", "injected-by-Forge");
        chainType.getMethod("add", String.class, transformerType)
                .invoke(chain, "BytecodeInjector", injector);

        System.out.println();
        System.out.println("  10.2 给 stamp() 的 HEAD 插指令");
        ClassLoader stampLoader = newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game);
        String stampAfter = readStamp(stampLoader);
        List<?> stampInjections = readInjections(stampLoader);
        System.out.println("    stamp = " + stampAfter + "   injections = " + stampInjections);
        check("返回值与注入前完全一致", baseStamp.equals(stampAfter), baseStamp + " vs " + stampAfter);
        check("注入的指令真的执行了", stampInjections.contains("injected-by-Forge"),
                String.valueOf(stampInjections));

        System.out.println();
        System.out.println("  10.3 给 tick(long) 插指令，验证参数/返回值都不受影响");
        injectorType.getMethod("plan", String.class, String.class, String.class)
                .invoke(injector, "tick", "(J)J", "injected-by-Forge-tick");
        ClassLoader tickLoader = newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game);
        Class<?> tickGame = Class.forName(game, true, tickLoader);
        Object tickInstance = tickGame.getMethod("get").invoke(null);
        long ticked = (Long) tickGame.getMethod("tick", long.class).invoke(tickInstance, 5L);
        List<?> tickInjections = readInjections(tickLoader);
        check("tick(5) 仍返回 6（语义没被破坏）", ticked == 6, String.valueOf(ticked));
        check("tick 的注入也生效", tickInjections.contains("injected-by-Forge-tick"),
                String.valueOf(tickInjections));

        System.out.println();
        System.out.println("  10.4 给带分支的 choose(boolean) 插指令（这才是 StackMapTable 的考验）");
        injectorType.getMethod("plan", String.class, String.class, String.class)
                .invoke(injector, "choose", "(Z)Ljava/lang/String;", "injected-by-Forge-choose");
        ClassLoader chooseLoader = newRound(gclType, new URL[]{sharedUrl}, platform, sharedDir, game);
        Class<?> chooseGame = Class.forName(game, true, chooseLoader);
        Object chooseInstance = chooseGame.getMethod("get").invoke(null);
        String yes = (String) chooseGame.getMethod("choose", boolean.class).invoke(chooseInstance, true);
        String no = (String) chooseGame.getMethod("choose", boolean.class).invoke(chooseInstance, false);
        List<?> chooseInjections = readInjections(chooseLoader);
        check("带分支的方法注入后行为不变", "yes".equals(yes) && "no".equals(no), yes + "/" + no);
        check("StackMapTable 偏移修正正确（修错这里会是 VerifyError）",
                chooseInjections.contains("injected-by-Forge-choose"), String.valueOf(chooseInjections));

        System.out.println();
        System.out.println("  10.5 注入只落在计划里的方法上");
        int before = chooseInjections.size();
        chooseGame.getMethod("registry").invoke(chooseInstance);
        List<?> after = readInjections(chooseLoader);
        check("没被注入的方法不产生记录", after.size() == before,
                before + " -> " + after.size());

        System.out.println();
        System.out.println("  这一步跨过了\"模拟\"：指令真的进了 Code 属性，返回值没变、副作用出现了。");
    }

    /** 读 Game 的注入记录。 */
    private static List<?> readInjections(ClassLoader loader) throws Exception {
        Class<?> gameType = Class.forName("mcbridge.shared.Game", true, loader);
        return (List<?>) gameType.getMethod("injections").invoke(null);
    }

    /**
     * [11] 宿主生命周期：Fabric 的 onInitialize 撞上 NeoForge 的注册窗口。
     *
     * 这是连接器最脏的一块活，两边语义直接对立：
     *
     *   Fabric   —— onInitialize 里随时能注册，注册立即进表，register 返回传进去的那个对象
     *   NeoForge —— 注册只在 RegisterEvent 的回调里有窗口，窗口一关立刻冻结，重名直接崩
     *
     * 桥不能改任何一边，只能把 Fabric 的注册调用先收下来，等窗口开了再灌进去。
     * 代价有两处，都在下面标出来了。
     */
    private static void runLifecycle(URLClassLoader platform, ClassLoader gameLoader, Path out)
            throws Exception {
        System.out.println();
        System.out.println("[11] 宿主生命周期：Fabric 的 onInitialize 撞上 NeoForge 的注册窗口");

        URLClassLoader host = new URLClassLoader(
                new URL[]{out.resolve("hostevent").toUri().toURL(),
                        out.resolve("regbridge").toUri().toURL()},
                gameLoader);
        URLClassLoader modL = new URLClassLoader(
                new URL[]{out.resolve("modlife").toUri().toURL()}, host);

        Class<?> simType = Class.forName("mcbridge.hostevent.NeoForgeSim", true, host);
        Class<?> gateType = Class.forName("mcbridge.hostevent.RegistryGate", true, host);
        Class<?> logType = Class.forName("mcbridge.hostevent.LifecycleLog", true, host);
        Class<?> bridgeType = Class.forName("mcbridge.regbridge.RegistryBridge", true, host);
        Class<?> specType = Class.forName("mcbridge.hostevent.NeoForgeSim$ModSpec", true, host);

        Object sim = simType.getConstructor().newInstance();
        Object gate = simType.getMethod("gate").invoke(sim);
        Object bridge = bridgeType.getMethod("activate", gateType).invoke(null, gate);

        // 窗口开的那一刻先看一眼：桥里攒了多少、宿主表里有多少，然后再灌
        int[] pendingAtWindow = new int[1];
        int[] gateAtWindow = new int[1];
        Runnable hook = () -> {
            try {
                pendingAtWindow[0] = ((List<?>) bridgeType.getMethod("pending").invoke(bridge)).size();
                gateAtWindow[0] = ((Number) gateType.getMethod("size").invoke(gate)).intValue();
                int n = ((Number) bridgeType.getMethod("flush").invoke(bridge)).intValue();
                logType.getMethod("add", String.class).invoke(null, "flush " + n);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        simType.getMethod("onRegister", Runnable.class).invoke(sim, hook);

        java.lang.reflect.Constructor<?> specCtor = specType.getConstructor(String.class, String.class);
        List<Object> specs = List.of(
                specCtor.newInstance("block_mod", "mcbridge.modlife.BlockMod"),
                specCtor.newInstance("item_mod", "mcbridge.modlife.ItemMod"),
                specCtor.newInstance("late_mod", "mcbridge.modlife.LateMod"));

        simType.getMethod("load", List.class, ClassLoader.class).invoke(sim, specs, modL);

        List<?> log = (List<?>) logType.getMethod("entries").invoke(null);

        System.out.println();
        System.out.println("  11.1 宿主这次启动的完整流水");
        for (Object line : log) {
            System.out.println("    " + line);
        }
        int windowAt = indexOf(log, "open-registry");
        int lastInit = lastIndexOfPrefix(log, "onInitialize ");
        check("onInitialize 全部发生在注册窗口开启之前", lastInit >= 0 && lastInit < windowAt,
                "lastInit=" + lastInit + " window=" + windowAt);

        System.out.println();
        System.out.println("  11.2 窗口开的那一刻");
        check("桥里攒了 4 条待注册，宿主注册表还是空的",
                pendingAtWindow[0] == 4 && gateAtWindow[0] == 0,
                "pending=" + pendingAtWindow[0] + " gate=" + gateAtWindow[0]);

        System.out.println();
        System.out.println("  11.3 flush 之后");
        int size = ((Number) gateType.getMethod("size").invoke(gate)).intValue();
        check("3 个 ID 落地（4 条里有一条撞名被挡）", size == 3, "size=" + size);

        System.out.println();
        System.out.println("  11.4 撞名的那条");
        Object entry = gateType.getMethod("entry", String.class).invoke(gate, "life:stone_bricks");
        String owner = entry == null
                ? null
                : (String) entry.getClass().getMethod("owner").invoke(entry);
        java.util.Set<?> conflicts = (java.util.Set<?>) gateType.getMethod("conflicts").invoke(gate);
        check("life:stone_bricks 被检出撞名，先注册的 block_mod 保留",
                conflicts.contains("life:stone_bricks") && "block_mod".equals(owner),
                "conflicts=" + conflicts + " owner=" + owner);

        System.out.println();
        System.out.println("  11.5 模组这一侧看到了什么");
        Class<?> blockType = Class.forName("mcbridge.modlife.BlockMod", true, modL);
        Object returned = blockType.getField("returned").get(null);
        Object immediate = blockType.getField("immediateLookup").get(null);
        check("register 的返回值还是模组自己传进去的对象（看起来成功了）",
                "block:stone_bricks".equals(returned), String.valueOf(returned));
        check("但注册完立刻 get 是 null —— 桥下真实存在的一处语义差",
                immediate == null, String.valueOf(immediate));

        System.out.println();
        System.out.println("  11.6 窗口关了之后还来注册");
        Class<?> lateType = Class.forName("mcbridge.modlife.LateMod", true, modL);
        Object late = lateType.getField("lateAction").get(null);
        boolean threw = false;
        String message = null;
        try {
            ((Runnable) late).run();
        } catch (IllegalStateException e) {
            threw = true;
            message = e.getMessage();
        }
        check("直接拒绝，且报得出是哪个 ID，不静默吞",
                threw && message != null && message.contains("life:too_late"),
                threw + " / " + message);

        List<?> rejected = (List<?>) bridgeType.getMethod("rejected").invoke(bridge);
        List<?> pendingAfter = (List<?>) bridgeType.getMethod("pending").invoke(bridge);
        check("被拒的那次没有留在待注册区", rejected.size() == 1 && pendingAfter.isEmpty(),
                "rejected=" + rejected.size() + " pending=" + pendingAfter.size());

        System.out.println();
        System.out.println("  第四道坎接上了：时点错位靠\"先收下 + 窗口开了再灌\"顶过去，");
        System.out.println("  代价是模组在 onInitialize 里查不到自己刚注册的东西。");
    }

    private static int indexOf(List<?> list, String needle) {
        for (int i = 0; i < list.size(); i++) {
            if (needle.equals(String.valueOf(list.get(i)))) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOfPrefix(List<?> list, String prefix) {
        for (int i = list.size() - 1; i >= 0; i--) {
            if (String.valueOf(list.get(i)).startsWith(prefix)) {
                return i;
            }
        }
        return -1;
    }

    private static Object describeJar(Path jar, Class<?> fmjType, Class<?> bridgeType) throws Exception {
        String json = readZipEntry(jar, "fabric.mod.json");
        Object fmj = fmjType.getMethod("parse", String.class).invoke(null, json);
        return bridgeType.getMethod("fromFabric", fmjType).invoke(null, fmj);
    }

    private static String readZipEntry(Path jar, String name) throws IOException {
        try (ZipFile zf = new ZipFile(jar.toFile())) {
            ZipEntry entry = zf.getEntry(name);
            if (entry == null) {
                throw new IOException("jar 里缺少 " + name + ": " + jar);
            }
            try (InputStream in = zf.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    private static boolean hasIssue(List<?> issues, String keyword) {
        for (Object issue : issues) {
            try {
                String level = (String) issue.getClass().getField("level").get(issue);
                String message = (String) issue.getClass().getField("message").get(issue);
                if ("error".equals(level) && message.contains(keyword)) {
                    return true;
                }
            } catch (ReflectiveOperationException ignored) {
                // 字段结构不符就跳过，不影响主流程
            }
        }
        return false;
    }

    private static boolean contains(List<?> registry, String owner) {
        for (Object item : registry) {
            if (String.valueOf(item).startsWith(owner + " ->")) {
                return true;
            }
        }
        return false;
    }

    private static ClassLoader makeGameLoader(URLClassLoader platform, URL sharedUrl, Path sharedDir)
            throws Exception {
        Class<?> type = Class.forName("mcbridge.shared.GameClassLoader", true, platform);
        return (ClassLoader) type
                .getConstructor(URL[].class, ClassLoader.class, Path.class)
                .newInstance(new URL[]{sharedUrl}, platform, sharedDir);
    }

    private static URLClassLoader attach(String entryClass, URL[] urls, ClassLoader parent) throws Exception {
        URLClassLoader side = new URLClassLoader(urls, parent);
        Class<?> entry = side.loadClass(entryClass);
        Method method = entry.getMethod("attach", URL[].class, ClassLoader.class);
        return (URLClassLoader) invoke(method, null, urls, parent);
    }

    private static void init(String entryClass, URLClassLoader loader) throws Exception {
        Class<?> entry = loader.loadClass(entryClass);
        Method method = entry.getMethod("init", URLClassLoader.class);
        invoke(method, null, loader);
    }

    private static Object invoke(Method method, Object target, Object... args) throws Exception {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        }
    }

    private static boolean canLoad(ClassLoader loader, String className) {
        try {
            loader.loadClass(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static boolean cannotLoad(ClassLoader loader, String className) {
        return !canLoad(loader, className);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  [通过] " + name);
        } else {
            failed++;
            System.out.println("  [失败] " + name + (detail == null || detail.isEmpty() ? "" : "  <- " + detail));
        }
    }
}
