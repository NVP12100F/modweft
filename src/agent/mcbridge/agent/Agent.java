package mcbridge.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.List;
import mcbridge.bridgemap.ClassFile;

/**
 * 一个最小的 -javaagent：只在真实 Minecraft 启动时拦一个类，给它的 main 注入一条指令。
 *
 * 靶子是 net.minecraft.client.main.Main#main([Ljava/lang/String;)V：
 *   · 静态方法、无参返回 void —— 注入序列的栈净变化为 0
 *   · 游戏启动的第一条就是它 —— 注入效果一定能在日志里看到
 *
 * 这是"注入器"从离线实验走到真实运行时的最后一步。
 */
public final class Agent {

    private static volatile Instrumentation instrumentation;

    /** 给 MixinService 的 IClassTracker 用：类是否已经被 JVM 加载。 */
    public static boolean isClassLoaded(String name) {
        Instrumentation inst = instrumentation;
        if (inst == null || name == null) {
            return false;
        }
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (name.equals(c.getName())) {
                return true;
            }
        }
        return false;
    }

    public static void refreshLoadedClasses() {
        Instrumentation inst = instrumentation;
        if (inst == null) {
            System.out.println("[agent] refresh skipped: no instrumentation");
            return;
        }
        System.out.println("[agent] refresh start, loaded=" + inst.getAllLoadedClasses().length);
        String[] targets = {
                "net.minecraft.core.MappedRegistry",
                "net.minecraft.resources.RegistryLoadTask",
                "net.minecraft.resources.RegistryDataLoader",
                "net.minecraft.core.RegistrySynchronization",
                // Entity 常在 access widener 注册前就被 Fabric/Mixin 加载；
                // retransform 只改字段可见性（不改 schema），把 dimensions 补成 public，
                // TFTeleporter 直接读 Entity.dimensions 才不会 IllegalAccessError。
                "net.minecraft.world.entity.Entity"
        };
        for (Class<?> c : inst.getAllLoadedClasses()) {
            boolean wanted = false;
            for (String t : targets) {
                if (t.equals(c.getName())) { wanted = true; break; }
            }
            if (!wanted || !inst.isModifiableClass(c)) continue;
            try {
                inst.retransformClasses(c);
                System.out.println("[agent] retransformed " + c.getName());
            } catch (Throwable t) {
                System.out.println("[agent] retransform " + c.getName() + " failed: " + t);
            }
        }
    }

    /** 找一个已经加载、且位于指定包里的类，作为 privateLookupIn 的锚点。 */
    public static Class<?> findLoadedClassInPackage(String pkg) {
        Instrumentation inst = instrumentation;
        if (inst == null || pkg == null) {
            return null;
        }
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (c.getPackageName().equals(pkg) && !c.isArray() && !c.isPrimitive()) {
                return c;
            }
        }
        return null;
    }

    private Agent() {}

    /**
     * Fabric Loader 的 Knot 自己拥有类加载、Mixin 和 Fabric API 语义。
     * 在 Fabric host 模式下 ModWeft 只能作为 guest transformer 存在。
     *
     * <p>注意：这里的早退只防止 premain 继续做注入，不能解决 classpath 冲突。
     * JVM 会把 -javaagent 的 jar 追加到 system classpath，Fabric 的
     * LoaderUtil.verifyClasspath 仍会看到这个 jar 里的 shaded ASM。
     * 因此 Fabric 配置必须使用独立的 mcbridge-fabric-bootstrap.jar；
     * 这个完整 agent 只用于 ModWeft host（原版/NeoForge 方向）。</p>
     */
    private static boolean isFabricKnot() {
        String command = System.getProperty("sun.java.command", "");
        if (command.isBlank()) {
            return false;
        }
        int space = command.indexOf(' ');
        String mainClass = space < 0 ? command : command.substring(0, space);
        return mainClass.equals("net.fabricmc.loader.impl.launch.knot.KnotClient")
                || mainClass.startsWith("net.fabricmc.loader.impl.launch.knot.");
    }

    public static void premain(String args, Instrumentation inst) {
        if (isFabricKnot()) {
            System.setProperty("mcbridge.agent.fabric_bypass", "true");
            System.out.println("[agent] Fabric Knot detected, ModWeft agent bypassed (Phase 0)");
            return;
        }
        // PCL 等启动器可能在版本 JSON 之外再追加同一条 -javaagent。
        // 同一个 agent 加载两次会把 Mixin 应用两遍，第二个 agent 会把第一个
        // 生成的 handler$... 当成普通方法并要求 @Overwrite。这里让第一个
        // agent 独占，后续重复加载直接退出，避免整局游戏被重复变换毁掉。
        String active = System.getProperty("mcbridge.agent.active");
        if (active != null) {
            System.out.println("[agent] duplicate javaagent ignored, first args=" + active
                    + ", duplicate args=" + args);
            return;
        }
        System.setProperty("mcbridge.agent.active", args == null ? "" : args);
        instrumentation = inst;
        System.out.println("[agent] loaded, args=" + args);
        // Forge 风格早期加载页：Minecraft 窗口出现前也能看到进度。
        LoadingScreen.start();
        LoadingScreen.update(3, "Starting ModWeft", "agent loaded");
        Diagnostics.boot(inst);
        LoadingScreen.update(8, "Installing bootstrap stubs", "net.fabricmc / forge annotations");
        // 桩 jar 单独进 bootstrap：net.fabricmc.* 对任何 loader 都可见。
        // 注意只有桩进去 —— agent 自己留在 app，否则内部类会跨 loader 分裂。
        try {
            java.io.File self = new java.io.File(Agent.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (!Boolean.getBoolean("mcbridge.meta")) {
                java.io.File stub = new java.io.File(self.getParentFile(), "mcbridge-stubs.jar");
                inst.appendToBootstrapClassLoaderSearch(new java.util.jar.JarFile(stub));
                Diagnostics.registerStubJar(stub.toPath());
                System.out.println("[agent] bootstrap path += " + stub.getName());
            } else {
                // Meta host uses Fabric Loader's real API, which must not be
                // shadowed by the stub jar on the bootstrap path.
                System.out.println("[agent] meta mode: bootstrap stubs skipped");
            }
            // Sodium 的 VertexSerializerFactory 运行时自己生成 serializer，需要 ASM。
            // 26.3 的 classpath 里没有 ASM，模组的子加载器也看不到 libraries，
            // 所以把 agent 同目录的 asm-*.jar 一并挂到 system classpath。
            java.io.File[] siblings = self.getParentFile().listFiles();
            if (siblings != null) {
                for (java.io.File f : siblings) {
                    if (f.isFile() && f.getName().startsWith("asm") && f.getName().endsWith(".jar")) {
                        inst.appendToSystemClassLoaderSearch(new java.util.jar.JarFile(f));
                        System.out.println("[agent] system path += " + f.getName());
                    }
                }
            }
            // Forge / NeoForge 平台库（NightConfig 等）放在 mcbridge\libs，
            // 不能让每个 Mod 自己重复打包；这里统一挂到 system classpath。
            java.io.File libs = new java.io.File(self.getParentFile(), "libs");
            if (libs.isDirectory()) {
                java.io.File[] jars = libs.listFiles();
                if (jars != null) {
                    for (java.io.File f : jars) {
                        if (f.isFile() && f.getName().endsWith(".jar")) {
                            inst.appendToSystemClassLoaderSearch(new java.util.jar.JarFile(f));
                            System.out.println("[agent] system path += libs/" + f.getName());
                        }
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[agent] cannot join bootstrap: " + t);
            LoadingScreen.log("bootstrap warning: " + t);
        }
        LoadingScreen.update(16, "Starting Mixin", "SpongePowered Mixin 0.8.7");
        // meta host 必须在 Mixin 之前装自己的 transformer，这样 Fabric AW /
        // NeoForge AT 先改访问级别，Mixin 再基于最终字节注入。
        if (Boolean.getBoolean("mcbridge.meta")) {
            try {
                java.nio.file.Path metaGameDir = java.nio.file.Path.of(System.getProperty(
                        "mcbridge.gameDir", System.getProperty("user.dir")));
                java.nio.file.Path metaMods = args == null || args.isBlank()
                        ? null : java.nio.file.Path.of(args);
                java.nio.file.Path metaGameJar = java.nio.file.Path.of(
                        System.getProperty("user.dir")).resolve("26.3.jar");
                if (!java.nio.file.Files.isRegularFile(metaGameJar)) {
                    metaGameJar = metaGameDir.resolve("versions/26.3/26.3.jar");
                }
                MetaHost.start(inst, metaGameDir, metaMods, metaGameJar);
            } catch (Throwable t) {
                System.out.println("[meta] init exception: " + t);
            }
        }
        // 真实 SpongePowered Mixin 先初始化；它必须作为第一级 transformer
        // 先看到原始类字节，ModWeft 自己的补丁在它之后再改。
        // 配置要等 ModLoader.scan() 读取 mods 后才注册，Mixin 在第一次
        // transform 时再 selectConfigs，所以这里先创建 transformer 不会漏配置。
        // CreativeModeTab 可能在 Mixin 初始化/模组扫描之前就被加载；
        // 用一个只处理它的最早 transformer 保证接口和分页字段一定补上。
        inst.addTransformer(new EarlyCreativeTabTransformer(), false);
        MixinBridge.prepare();
        MixinBridge.addConfiguration("modweft_agent.mixins.json");
        if (Boolean.getBoolean("mcbridge.meta")) {
            try {
                int flushed = mcbridge.meta.UnifiedMixinService.flush();
                System.out.println("[meta] mixin configs flushed=" + flushed);
            } catch (Throwable t) {
                System.out.println("[meta] mixin config flush failed: " + t);
            }
            try {
                MetaHost.startPreLaunch();
            } catch (Throwable t) {
                System.out.println("[meta] Fabric preLaunch failed: " + t);
                t.printStackTrace(System.out);
            }
        }
        LoadingScreen.update(26, "Mixin ready", MixinBridge.status());
        // MainTransformer 必须最后看到最终字节：它既做 AW 也做注入。
        // 先装 Mixin，再装 Main；后者拿到前者输出后再放宽访问。
        inst.addTransformer(new MixinBridge.Transformer(), false);
        if (Boolean.getBoolean("mcbridge.meta")) {
            // After Mixin: add the Fabric client lifecycle hook to the already
            // woven Minecraft class, so Mixin's LVT generator sees the original
            // constructor.  Must be before MainTransformer, which may reshape
            // the same method.
            inst.addTransformer(new FabricEntrypointTransformer(), false);
        }
        inst.addTransformer(new MainTransformer(), false);
        if (Boolean.getBoolean("mcbridge.meta")) {
            // Added last so the JVM invokes it before Mixin/MainTransformer;
            // this gives Fabric AW and NeoForge AT the original class bytes.
            MetaHost.install(inst);
        }
        // 反过来会出事：扫模组时要加载处理类，类校验会顺手把 MinecraftServer 之类的
        // 目标类提前载进来 —— 那时钩子还没登记全，注入直接落空，后面加载只会拿缓存。
        // 参数是 mods 目录的绝对路径；不传就等于没有模组。
        java.nio.file.Path mods = args == null || args.isBlank() ? null : java.nio.file.Path.of(args);
        if (Boolean.getBoolean("mcbridge.meta")) {
            // Mixin handlers injected into vanilla classes are resolved by the
            // system loader.  Mod classes referenced from those handlers must
            // therefore be visible to the system loader even though Fabric/
            // NeoForge adapters keep their own discovery state.
            ModLoader.appendToSystem(inst, mods);
            System.out.println("[meta] host ModLoader.scan skipped; adapters own discovery");
        } else {
            ModLoader.appendToSystem(inst, mods);
            LoadingScreen.update(38, "Scanning mods", mods == null ? "no mods directory" : mods.toString());
            ModLoader.scan(mods);
        }
        LoadingScreen.update(52, "Waiting for Minecraft", "mods loaded, registry window pending");
        System.out.println("[agent] mixin backend = " + MixinBridge.status());
    }

    /** 注意：transform 里抛出的异常会被 JVM 吞掉，所以自己全接住并打印。 */
    /** 只补 CreativeModeTab；必须在 Mixin 初始化前注册，避开早期类加载。 */
    static final class EarlyCreativeTabTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> beingRedefined,
                                ProtectionDomain domain, byte[] bytes) {
            if (!"net/minecraft/world/item/CreativeModeTab".equals(className)
                    || !MainTransformer.hasFabricCreativeTab()) {
                return null;
            }
            byte[] out = MainTransformer.patchCreativeModeTab(bytes);
            if (out != null && !java.util.Arrays.equals(out, bytes)) {
                System.out.println("[agent] early CreativeModeTab bridge  "
                        + bytes.length + " -> " + out.length);
                return out;
            }
            return null;
        }
    }

    static final class MainTransformer implements ClassFileTransformer {

        private static boolean isNeoPlatform() {
            String p = System.getProperty("mcbridge.platform", "");
            p = p.toLowerCase(java.util.Locale.ROOT);
            return p.contains("neo") || p.contains("forge");
        }

        private static boolean hasSystemResource(String name) {
            try {
                return ClassLoader.getSystemResource(name) != null;
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> beingRedefined,
                                ProtectionDomain domain, byte[] bytes) {
            if (className == null) {
                return null;
            }
            // 旁路观察：来源归属 + 缺类探测，然后才是真正的改写。
            Diagnostics.noteClass(className, domain);
            Diagnostics.scanReferences(loader, className, bytes, domain);
            byte[] out = transformClass(loader, className, beingRedefined, domain, bytes);
            if (out != null && !java.util.Arrays.equals(out, bytes)) {
                Diagnostics.notePatch(className, bytes.length, out.length);
            }
            return out;
        }

        private byte[] transformClass(ClassLoader loader, String className, Class<?> beingRedefined,
                                      ProtectionDomain domain, byte[] bytes) {
            if (className == null) {
                return null;
            }
            boolean atApplied = false;
            // NeoForge / Forge 的 accesstransformer.cfg 在扫描 mods 时收集；
            // 这里先改访问级别，后面的 Mixin / 专用补丁都基于改过的字节。
            if (!className.startsWith("mcbridge/")) {
                try {
                    byte[] at = ModLoader.applyAccessTransformers(className, bytes);
                    if (at != null) {
                        bytes = at;
                        atApplied = true;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] AT dispatch failed for " + className + ": " + t);
                }
            }
            // Fabric ServerLifecycleEvents 桥。MinecraftServer 整个类会被 Mixin 重写，
            // 我们在它上面做的注入会被 Mixin 的输出覆盖（实测 loadLevel/prepareLevels
            // 的钩子全部丢失）。IntegratedServer 不是 Mixin 目标，把起点和终点挂在
            // 它的构造器和 initServer 上，停止事件在回到主菜单时收尾。
            if ("net/minecraft/client/server/IntegratedServer".equals(className)) {
                try {
                    byte[] cur = bytes;
                    byte[] out = ClassFile.parse(cur).injectTailWithThis(
                            "<init>", "(Ljava/lang/Thread;Lnet/minecraft/client/Minecraft;"
                                    + "Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;"
                                    + "Lnet/minecraft/server/packs/repository/PackRepository;"
                                    + "Lnet/minecraft/server/WorldStem;"
                                    + "Ljava/util/Optional;"
                                    + "Lnet/minecraft/server/Services;"
                                    + "Lnet/minecraft/server/level/progress/LevelLoadListener;)V",
                            "agent:fabric-server-starting",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out != null) {
                        cur = out;
                    }
                    out = ClassFile.parse(cur).injectTailWithThis(
                            "initServer", "()Z", "agent:fabric-server-started",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out != null) {
                        cur = out;
                    }
                    if (cur != bytes) {
                        System.out.println("[agent] Fabric server lifecycle hooks installed");
                        return cur;
                    }
                    System.out.println("[agent] Fabric server lifecycle points missing");
                } catch (Throwable t) {
                    System.out.println("[agent] Fabric server lifecycle hook failed: " + t);
                }
            }
            // TACZ 26.3 的 IlluminatedMaterials$Translucent 直接读
            // RenderPipelines.OIT_ENTITY_SNIPPET；该字段在 26.3 运行库里是
            // private（26.2 开发库曾是可见的），触发 IllegalAccessError。
            // 这里按 AW 语义把它改成 public。
            if ("net/minecraft/client/renderer/RenderPipelines".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    int widened = cf.makeAllFieldsPublic();
                    if (widened > 0) {
                        byte[] patched = cf.toBytes();
                        System.out.println("[agent] RenderPipelines fields widened " + widened
                                + "  " + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] RenderPipelines widen failed: " + t);
                }
            }
            // TACZ 的 IlluminatedMaterials 直接调 RenderType.create(String, RenderSetup)。
            // 26.3 里它是 private，TACZ 的 AW 没声明，持枪渲染第一帧会 IllegalAccessError。
            if ("net/minecraft/client/renderer/rendertype/RenderType".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.makeMethodPublic("create",
                            "(Ljava/lang/String;Lnet/minecraft/client/renderer/rendertype/RenderSetup;)"
                                    + "Lnet/minecraft/client/renderer/rendertype/RenderType;")) {
                        byte[] patched = cf.toBytes();
                        System.out.println("[agent] RenderType.create widened to public  "
                                + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] RenderType.create widen failed: " + t);
                }
            }
            // Iris 原生 HAND_CUTOUT 只声明 OPAQUE 阶段；TACZ 的枪在第一人称
            // translucent pass 里也会走 hand_cutout，导致 ExtendedShader 没有
            // TRANSLUCENT variant。给 HAND_CUTOUT* 补上 TRANSLUCENT 阶段。
            if ("net/irisshaders/iris/pipeline/programs/ShaderKey".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] out = cf.injectHeadObjectHook("getRenderPhases", "()Ljava/util/List;",
                            "mcbridge/agent/Hook", "irisRenderPhases",
                            "(Ljava/lang/Object;)Ljava/lang/Object;", "java/util/List");
                    if (out != null) {
                        System.out.println("[agent] Iris hand_cutout render phases  "
                                + bytes.length + " -> " + out.length);
                        return out;
                    }
                    System.out.println("[agent] Iris hand_cutout render phases: "
                            + "getRenderPhases not found");
                } catch (Throwable t) {
                    System.out.println("[agent] Iris hand_cutout render phases failed: " + t);
                }
            }
            // Iris 的 ColorAttachmentPlan.Builder 把 program 名映射到
            // attachment targets。TACZ 的 illuminated_cutout_hand 在 Iris 里
            // 被匹配成 hand_cutout，但 Complementary 的 builder 只登记了
            // hand / hand_translucent。构建 plan 之前把 hand_cutout 作为
            // hand 的别名写进 requests，plan 里就有同 targets 的 program，
            // getAttachmentPlan 与 ColorAttachmentPlan.program 都能命中。
            if ("net/irisshaders/iris/targets/ColorAttachmentPlan$Builder".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] patched = cf.injectHeadWithThis("buildGroups", "(I)Ljava/util/List;",
                            "agent:iris-hand-cutout-alias", "mcbridge/agent/Hook",
                            "irisAliasBuilder", "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (patched != null) {
                        ClassFile cf2 = ClassFile.parse(patched);
                        byte[] out = cf2.injectHeadWithThis("build",
                                "(I)Lnet/irisshaders/iris/targets/ColorAttachmentPlan;",
                                "agent:iris-hand-cutout-alias", "mcbridge/agent/Hook",
                                "irisAliasBuilder", "(Ljava/lang/String;Ljava/lang/Object;)V");
                        if (out != null) {
                            System.out.println("[agent] Iris hand_cutout plan alias  "
                                    + bytes.length + " -> " + out.length);
                            return out;
                        }
                        System.out.println("[agent] Iris hand_cutout plan alias: "
                                + "build hook only (buildGroups)");
                        return patched;
                    }
                    System.out.println("[agent] Iris hand_cutout plan alias: "
                            + "buildGroups not found");
                } catch (Throwable t) {
                    System.out.println("[agent] Iris hand_cutout plan alias failed: " + t);
                }
            }
            // Iris 的 HandRenderer.isActive() 一旦为 true，TACZ 会把自定义
            // hand_cutout 管线交给 Iris 的手部 pass，而 Iris 没有对应的
            // attachment plan，第一人称持枪直接崩。持 TACZ 枪时让 Iris 走
            // 普通手部路径（等价于 Iris 关闭 shader 时的行为）。
            if ("net/irisshaders/iris/pathways/HandRenderer".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] patched = cf.injectHeadReturnable("isActive", "()Z",
                            "agent:iris-hand-active", false);
                    if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                        System.out.println("[agent] Iris HandRenderer.isActive TACZ guard  "
                                + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] Iris HandRenderer guard failed: " + t);
                }
            }
            // TACZ 的子弹/部分自定义实体在 host 下没有注册 EntityRenderer，
            // EntityRenderDispatcher.shouldRender 会直接 NPE。渲染前先查一次，
            // 没有 renderer 就跳过这个实体。
            if ("net/minecraft/client/renderer/entity/EntityRenderDispatcher".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] patched = cf.injectHeadCancelArgs("shouldRender",
                            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z",
                            "agent:entity-renderer-guard", true);
                    if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                        System.out.println("[agent] EntityRenderDispatcher missing-renderer guard  "
                                + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] EntityRenderDispatcher guard failed: " + t);
                }
            }
            // agent 自己的类永远不需要改写。更要紧的是：transform 里会调
            // ModLoader.awRulesFor，若此时正在定义的正是 ModLoader 本身，
            // 就会在同一线程里递归触发它的定义，抛
            // LinkageError: attempted duplicate class definition。
            if (className.startsWith("mcbridge/")) {
                return null;
            }
            // fabric-rendering-v1 的 RenderStateMixin 是多目标 mixin；若它在
            // 目标类加载之后才注册，EntityRenderState 不会获得 setData。
            // TACZ 的 NativeMuzzleEffects 直接调用该方法，所以这里做等价补桥。
            if ("net/minecraft/client/renderer/entity/state/EntityRenderState".equals(className)
                    && hasFabricClass("net/fabricmc/fabric/api/client/rendering/v1/FabricRenderState.class")) {
                byte[] patched = patchEntityRenderState(bytes);
                if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                    return patched;
                }
            }
            // 原版 ClientTooltipComponent.create 只认 BundleTooltip / ActivePlayersTooltip。
            // TACZ 的 GunTooltip 走 Fabric ClientTooltipComponentCallback；若
            // fabric-rendering-v1 的 ClientTooltipComponentMixin 没织入，悬停枪械会抛
            // Unknown TooltipComponent。这里在 create 头部直接问回调，拿到就返回。
            if ("net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipComponent"
                    .equals(className)) {
                try {
                    byte[] patched = ClassFile.parse(bytes).injectHeadObjectHook(
                            "create",
                            "(Lnet/minecraft/world/inventory/tooltip/TooltipComponent;)"
                                    + "Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipComponent;",
                            "mcbridge/agent/Hook", "createClientTooltip",
                            "(Ljava/lang/Object;)Ljava/lang/Object;",
                            "net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipComponent");
                    if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                        System.out.println("[agent] ClientTooltipComponent.create hook  "
                                + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] ClientTooltipComponent hook failed: " + t);
                }
            }
            // TACZ 的 gun pack display/geo/texture 依赖 Fabric ResourceLoader 的
            // reload listener。host 的 SimpleReloadInstanceMixin 没有织入时，
            // listener 注册了但从不执行，ClientIndexManager 只能看到 index。
            // 在 ClientIndexManager.reload() 头部手动跑一遍 TACZ 自己的 listener。
            if ("com/tacz/guns/client/resource/ClientIndexManager".equals(className)) {
                try {
                    byte[] patched = ClassFile.parse(bytes).injectHead(
                            "reload", "()V",
                            "agent:tacz-reload", "mcbridge/agent/Hook",
                            "recordCall", "(Ljava/lang/String;)V");
                    if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                        System.out.println("[agent] ClientIndexManager.reload hook  "
                                + bytes.length + " -> " + patched.length);
                        return patched;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] ClientIndexManager reload hook failed: " + t);
                }
            }
            // fabric-creative-tab-api-v1 的 CreativeModeTabMixin 若晚于类加载，
            // CreativeModeTabs.paginateTabs 会把每个 tab 强转成 FabricCreativeModeTabImpl。
            // 给 CreativeModeTab 补接口和分页字段，避免打开创造模式物品栏时 ClassCastException。
            if ("net/minecraft/world/item/CreativeModeTab".equals(className)
                    && hasFabricCreativeTab()) {
                byte[] patched = patchCreativeModeTab(bytes);
                if (patched != null && !java.util.Arrays.equals(patched, bytes)) {
                    return patched;
                }
            }
            // 原版加载画面由 LoadingOverlayMixin 在 TAIL 补字标；这里不再手改
            // LoadingOverlay 的字节码，避免 StackMapTable 被破坏导致整块黑屏。
            // 加载页要等真正的标题界面构造完、并且画出第一帧再收；直接用
            // TitleScreen.init / extractRenderState 作为信号，不依赖私有字段。
            if ("net/minecraft/client/gui/screens/TitleScreen".equals(className)) {
                try {
                    byte[] cur = bytes;
                    byte[] init = ClassFile.parse(cur).injectTail(
                            "init", "()V",
                            "agent:title-init",
                            "mcbridge/agent/Hook", "record", "(Ljava/lang/String;)V");
                    if (init != null) {
                        System.out.println("[agent] injected TitleScreen.init TAIL  "
                                + cur.length + " -> " + init.length);
                        cur = init;
                    }
                    byte[] frame = ClassFile.parse(cur).injectHead(
                            "extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
                            "agent:title-frame",
                            "mcbridge/agent/Hook", "record", "(Ljava/lang/String;)V");
                    if (frame != null) {
                        System.out.println("[agent] injected TitleScreen.extractRenderState HEAD  "
                                + cur.length + " -> " + frame.length);
                        cur = frame;
                    }
                    if (cur != bytes) {
                        // 不能在这里 return：后面还有通用 specs 注入，
                        // hello 的 WorldEntryMixin 就挂在 TitleScreen#init TAIL。
                        // 早退会把它的注入吞掉，测试世界永远不建。
                        bytes = cur;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] TitleScreen splash hooks failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/impl/object/builder/FabricEntityDataRegistryImpl"
                    .equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.overrideMethodBodyWithStaticCall(
                            "register",
                            "(Lnet/minecraft/resources/Identifier;Lnet/minecraft/network/syncher/EntityDataSerializer;)V",
                            "mcbridge/agent/Hook", "registerEntityDataSerializer",
                            "(Ljava/lang/Object;Ljava/lang/Object;)V")) {
                        System.out.println("[agent] FabricEntityDataRegistryImpl.register redirected");
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] FabricEntityDataRegistry register patch failed: " + t);
                }
            }
            if ("net/minecraft/world/item/crafting/Ingredient".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    boolean changed = cf.clearClassFinal();
                    int n = cf.makeConstructorsPublic();
                    int m = cf.makeAllMethodsPublic();
                    byte[] withCodec = cf.injectTail(
                            "<clinit>", "()V",
                            "agent:fabric-ingredient-codec",
                            "mcbridge/agent/Hook", "applyFabricIngredientCodec", "()V");
                    if (withCodec != null) {
                        System.out.println("[agent] Ingredient opened for Fabric custom ingredients: final="
                                + changed + " ctors=" + n + " codec-tail=yes");
                        return withCodec;
                    }
                    if (changed || n > 0) {
                        System.out.println("[agent] Ingredient opened for Fabric custom ingredients: final="
                                + changed + " ctors=" + n);
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] Ingredient widen failed: " + t);
                }
            }
            if ("net/minecraft/resources/RegistryLoadTask".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] out = cf.injectHeadWithThis(
                            "freezeRegistry", "(Ljava/util/Map;)Z",
                            "agent:bind-task",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out != null) {
                        System.out.println("[agent] RegistryLoadTask freeze binder installed");
                        return out;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] RegistryLoadTask freeze binder failed: " + t);
                }
            }
            if ("net/minecraft/resources/RegistryDataLoader".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    int n = cf.makeAllFieldsWritable();
                    if (n > 0) {
                        System.out.println("[agent] RegistryDataLoader fields writable " + n);
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] RegistryDataLoader widen failed: " + t);
                }
            }
            if ("net/minecraft/core/RegistrySynchronization".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    int n = cf.makeAllFieldsWritable();
                    if (n > 0) {
                        System.out.println("[agent] RegistrySynchronization fields writable " + n);
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] RegistrySynchronization widen failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/mixin/object/builder/EntityDataSerializersAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setObjectHookReturn(
                            "fabric_getDataHandlers",
                            "()Lnet/minecraft/util/CrudeIncrementalIntIdentityHashBiMap;",
                            "mcbridge/agent/Hook", "getEntityDataSerializers",
                            "()Ljava/lang/Object;",
                            "net/minecraft/util/CrudeIncrementalIntIdentityHashBiMap");
                    if (fixed != null) {
                        System.out.println("[agent] EntityDataSerializersAccessor patched");
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] EntityDataSerializersAccessor patch failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/impl/client/keymapping/KeyMappingRegistryImpl"
                    .equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.overrideMethodBodyWithStaticCall(
                            "registerKeyMapping",
                            "(Lnet/minecraft/client/KeyMapping;Lnet/fabricmc/fabric/api/client/"
                                    + "keymapping/v1/KeyMappingContext;)Lnet/minecraft/client/KeyMapping;",
                            "mcbridge/agent/Hook", "registerLateKeyMapping",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")) {
                        System.out.println("[agent] late KeyMapping registration bridged");
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] KeyMapping bridge failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/mixin/client/rendering/ModelLayersAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setObjectHookReturn(
                            "getLayers", "()Ljava/util/Set;",
                            "mcbridge/agent/Hook", "getModelLayers", "()Ljava/util/Set;",
                            "java/util/Set");
                    if (fixed != null) {
                        System.out.println("[agent] ModelLayersAccessor patched");
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] ModelLayersAccessor patch failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/mixin/client/rendering/AtlasManagerAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setObjectHookReturn(
                            "getKnownAtlases", "()Ljava/util/List;",
                            "mcbridge/agent/Hook", "getKnownAtlases", "()Ljava/util/List;",
                            "java/util/List");
                    if (fixed != null) {
                        System.out.println("[agent] AtlasManagerAccessor patched");
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] AtlasManagerAccessor patch failed: " + t);
                }
            }
            // TF 首次穿门 2.5 分钟主要耗在 loadSurroundingArea 的 5x5 串行区块
            // 加载。这里把内层实现换成 1x1，保留 TF 自己的安全落点/fallback。
            if ("twilightforest/world/TFTeleporter".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    boolean changed = cf.overrideMethodBodyWithStaticCall(
                            "loadSurroundingArea",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;)V",
                            "mcbridge/agent/Hook", "loadTfSurroundingArea",
                            "(Ljava/lang/Object;Ljava/lang/Object;)V");
                    if (changed) {
                        System.out.println("[agent] TFTeleporter.loadSurroundingArea -> 1x1 preload");
                    }
                    boolean narrowed = cf.patchBipush(
                            "findPortalCoords",
                            "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;Ljava/util/function/Predicate;Z)Lnet/minecraft/core/BlockPos;",
                            16, 4);
                    if (narrowed) {
                        System.out.println("[agent] TFTeleporter.findPortalCoords scan 16 -> 4");
                    }
                    if (changed || narrowed) {
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] TFTeleporter preload patch failed: " + t);
                }
            }
            // TF 的 access widener 规则在 Entity 首次加载时没赶上；这里在
            // AttachmentTarget 的早退之前先放宽 dimensions，保证 retransform
            // 也一定带上这个字段可见性。
            if ("net/minecraft/world/entity/Entity".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.makeFieldPublic("dimensions",
                            "Lnet/minecraft/world/entity/EntityDimensions;")) {
                        bytes = cf.toBytes();
                        System.out.println("[agent] Entity.dimensions widened to public");
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] Entity.dimensions widen failed: " + t);
                }
            }
            // NeoForge 把 getCapability 补在 Level / BlockEntity / ItemStack / Entity 上，
            // 模组是直接 invokevirtual 调的。mcbridge 没有这些方法的字节码，
            // 用一个带 default 方法的接口挂上去，让方法解析能落到默认实现。
            if (isNeoPlatform()) {
                String capIface = "net/neoforged/neoforge/capabilities/ICapabilityHolder";
                boolean capTarget = "net/minecraft/world/level/Level".equals(className)
                        || "net/minecraft/world/level/block/entity/BlockEntity".equals(className)
                        || "net/minecraft/world/item/ItemStack".equals(className)
                        || "net/minecraft/world/entity/Entity".equals(className);
                if (capTarget && hasSystemResource("net/neoforged/neoforge/capabilities/BlockCapability.class")) {
                    try {
                        ClassFile cf = ClassFile.parse(bytes);
                        byte[] withInterface = cf.addInterface(capIface);
                        System.out.println("[agent] capability holder added to " + className);
                        return withInterface;
                    } catch (Throwable t) {
                        System.out.println("[agent] add capability holder to " + className + " failed: " + t);
                    }
                }
            }
            // Fabric API 的 AttachmentTargetsMixin 是多目标“加方法”mixin，
            // mcbridge 的注解注入管线不会把新增方法合并进 Entity。TF 的
            // TFDataAttachments.getOrCreate 直接 invokevirtual Entity.getAttached，
            // 缺这个方法会在传送门碰到物品实体时 NoSuchMethodError。
            if ("net/minecraft/world/entity/Entity".equals(className)
                    && hasSystemResource(
                    "net/fabricmc/fabric/api/attachment/v1/AttachmentTarget.class")) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] withInterface = cf.addInterface(
                            "net/fabricmc/fabric/api/attachment/v1/AttachmentTarget");
                    ClassFile target = ClassFile.parse(withInterface);
                    boolean changed = target.addHookDelegateMethodIfMissing(
                            "getAttached",
                            "(Lnet/fabricmc/fabric/api/attachment/v1/AttachmentType;)Ljava/lang/Object;",
                            "getAttached",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                    changed |= target.addHookDelegateMethodIfMissing(
                            "setAttached",
                            "(Lnet/fabricmc/fabric/api/attachment/v1/AttachmentType;Ljava/lang/Object;)Ljava/lang/Object;",
                            "setAttached",
                            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                    changed |= target.addHookDelegateMethodIfMissing(
                            "hasAttached",
                            "(Lnet/fabricmc/fabric/api/attachment/v1/AttachmentType;)Z",
                            "hasAttached",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Z");
                    if (changed) {
                        System.out.println("[agent] AttachmentTarget added to Entity");
                    }
                    // 存读档：Entity 是加过接口的那一版，继续往上注入。
                    byte[] attachBytes = changed ? target.toBytes() : withInterface;
                    byte[] saved = ClassFile.parse(attachBytes).injectHeadWithThisAndArg(
                            "saveWithoutId",
                            "(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                            "agent:attach-save", "mcbridge/agent/Hook", "captureAttachments",
                            "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V");
                    if (saved != null) {
                        attachBytes = saved;
                        System.out.println("[agent] Entity attachment save hook installed");
                    } else {
                        System.out.println("[agent] Entity.saveWithoutId not found, attachment save skipped");
                    }
                    byte[] restored = ClassFile.parse(attachBytes).injectHeadWithThisAndArg(
                            "load",
                            "(Lnet/minecraft/world/level/storage/ValueInput;)V",
                            "agent:attach-load", "mcbridge/agent/Hook", "restoreAttachments",
                            "(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V");
                    if (restored != null) {
                        attachBytes = restored;
                        System.out.println("[agent] Entity attachment load hook installed");
                    } else {
                        System.out.println("[agent] Entity.load not found, attachment load skipped");
                    }
                    if (changed || saved != null || restored != null) {
                        return attachBytes;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] add AttachmentTarget to Entity failed: " + t);
                }
            }
            // Fabric BlockGetter API 的 RenderDataBlockEntity 是 default 方法；
            // Sodium 的 FabricLevelAccess 直接 invokevirtual BlockEntity.getRenderData()，
            // 不把接口挂到 BlockEntity 上就会 NoSuchMethodError。
            if ("net/minecraft/world/level/block/entity/BlockEntity".equals(className)
                    && hasSystemResource(
                    "net/fabricmc/fabric/api/blockgetter/v2/RenderDataBlockEntity.class")) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    byte[] withInterface = cf.addInterface(
                            "net/fabricmc/fabric/api/blockgetter/v2/RenderDataBlockEntity");
                    if (withInterface != bytes) {
                        System.out.println("[agent] RenderDataBlockEntity added to BlockEntity");
                        return withInterface;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] add RenderDataBlockEntity failed: " + t);
                }
            }
            // 包级私有内部类会被 mixin 直接引用；必须在“无注入”早退之前加 public。
            if (className.startsWith("net/minecraft/world/level/chunk/PalettedContainer$")) {
                byte[] pub = ClassFile.makeClassPublic(bytes);
                if (pub != bytes) {
                    System.out.println("[agent] widen " + className + " to public");
                    return pub;
                }
            }
            if (className.startsWith("net/minecraft/world/inventory/MenuType$")) {
                byte[] pub = ClassFile.makeClassPublic(bytes);
                if (pub != bytes) {
                    System.out.println("[agent] widen " + className + " to public");
                    return pub;
                }
            }
            boolean widenedAccess = "net/minecraft/world/entity/Entity".equals(className);
            // Access Widener：在类加载时把宿主类/模组类按 fabric.mod.json 的规则放宽。
            // 必须放在所有注入和早退之前，否则 StructureStart 这类类已经先被解析成
            // final，TFStructureStart 继承时直接 ICCE。
            try {
                java.util.List<String[]> aw = ModLoader.awRulesFor(className);
                if (!aw.isEmpty()) {
                    ClassFile cf = ClassFile.parse(bytes);
                    int n = cf.applyAccessWidener(aw);
                    if (n > 0) {
                        bytes = cf.toBytes();
                        widenedAccess = true;
                        System.out.println("[agent] access widener applied " + n
                                + " rule(s) to " + className);
                    }
                }
            } catch (Throwable t) {
                System.out.println("[agent] access widener " + className + " failed: " + t);
            }
            // 带 Access Widener 的 Mod（目前是暮色森林）需要跨包直接 new 方块、
            // 调 Blocks 的私有工具方法、以及 BlockEntityType.addValidBlock。
            // 只在存在 AW 规则的实例里放宽，避免影响普通 Fabric 混加基线。
            if (ModLoader.hasAccessWidenerRules()) {
                try {
                    if (className.startsWith("net/minecraft/world/level/block/")
                            && !className.substring("net/minecraft/world/level/block/".length()).contains("/")) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeConstructorsPublic();
                        if (n > 0) {
                            System.out.println("[agent] block constructors widened " + n + " in " + className);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/world/level/block/Blocks".equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllMethodsPublic();
                        if (n > 0) {
                            System.out.println("[agent] Blocks methods widened " + n);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/world/level/block/entity/BlockEntityType".equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        if (cf.addVoidMethodIfMissing("addValidBlock",
                                "(Lnet/minecraft/world/level/block/Block;)V")) {
                            System.out.println("[agent] BlockEntityType.addValidBlock stub added");
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/world/entity/SpawnPlacements".equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllMethodsPublic();
                        if (n > 0) {
                            System.out.println("[agent] SpawnPlacements methods widened " + n);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
            if ("net/minecraft/client/resources/model/sprite/AtlasManager".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    int n = cf.redirectStaticFieldGet(
                            "<init>", "(Lnet/minecraft/client/renderer/texture/TextureManager;I)V",
                            "net/minecraft/client/resources/model/sprite/AtlasManager",
                            "KNOWN_ATLASES",
                            "Ljava/util/List;",
                            "mcbridge/agent/Hook", "getKnownAtlases", "()Ljava/util/List;");
                    if (n > 0) {
                        System.out.println("[agent] AtlasManager constructor merged Fabric atlases: " + n);
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] AtlasManager ctor patch failed: " + t);
                }
            }
            if ("net/minecraft/client/model/geom/EntityModelSet".equals(className)) {
                try {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.overrideMethodBodyWithStaticCall(
                            "vanilla", "()Lnet/minecraft/client/model/geom/EntityModelSet;",
                            "mcbridge/agent/Hook", "createEntityModelSet",
                            "()Ljava/lang/Object;")) {
                        System.out.println("[agent] EntityModelSet.vanilla merged with Fabric layers");
                        return cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] EntityModelSet.vanilla patch failed: " + t);
                }
            }
            if ("net/minecraft/client/model/geom/ModelLayers".equals(className)) {
                ClassFile cf = ClassFile.parse(bytes);
                int n = cf.makeAllFieldsPublic();
                if (n > 0) {
                    System.out.println("[agent] ModelLayers fields widened " + n);
                    bytes = cf.toBytes();
                    widenedAccess = true;
                }
            }
            if ("net/minecraft/client/gui/screens/MenuScreens".equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllMethodsPublic();
                        if (n > 0) {
                            System.out.println("[agent] MenuScreens methods widened " + n);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/client/gui/screens/MenuScreens$ScreenConstructor"
                            .equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        if (cf.makeClassPublic()) {
                            System.out.println("[agent] MenuScreens$ScreenConstructor made public");
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/client/renderer/entity/EntityRenderers".equals(className)
                            || "net/minecraft/client/renderer/blockentity/BlockEntityRenderers"
                            .equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllMethodsPublic();
                        if (n > 0) {
                            System.out.println("[agent] renderer registry methods widened " + n
                                    + " in " + className);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen".equals(className)
                            || "net/fabricmc/fabric/impl/client/creativetab/FabricCreativeGuiComponents".equals(className)
                            || "net/fabricmc/fabric/mixin/creativetab/client/CreativeModeInventoryScreenMixin".equals(className)) {
                        byte[] pagePatched = patchCreativeGetPage(bytes);
                        if (pagePatched != null && !java.util.Arrays.equals(pagePatched, bytes)) {
                            bytes = pagePatched;
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/world/item/CreativeModeTabs".equals(className)) {
                        byte[] tabPatched = patchCreativeTabsPaginate(bytes);
                        if (tabPatched != null && !java.util.Arrays.equals(tabPatched, bytes)) {
                            bytes = tabPatched;
                            widenedAccess = true;
                        }
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllFieldsPublic();
                        if (n > 0) {
                            System.out.println("[agent] CreativeModeTabs fields widened " + n);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if (className.startsWith("net/minecraft/client/color/item/")) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllFieldsPublic();
                        if (n > 0) {
                            System.out.println("[agent] item tint fields widened " + n
                                    + " in " + className);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if (className.startsWith("net/minecraft/client/renderer/item/properties/")) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeAllFieldsPublic();
                        if (n > 0) {
                            System.out.println("[agent] item model properties fields widened " + n
                                    + " in " + className);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                    if ("net/minecraft/world/inventory/MenuType".equals(className)) {
                        ClassFile cf = ClassFile.parse(bytes);
                        int n = cf.makeConstructorsPublic();
                        if (n > 0) {
                            System.out.println("[agent] MenuType constructors widened " + n);
                            bytes = cf.toBytes();
                            widenedAccess = true;
                        }
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] aw host widening " + className + " failed: " + t);
                }
            }
            // 没有 access widener 时，给 Lithium 这类直接调用 protected 成员的情况做最小放宽。
            // 必须放在“无注入”早退之前：Fluid / WalkNodeEvaluator 本身不一定有 mixin 目标。
            try {
                if ("net/minecraft/world/level/material/Fluid".equals(className)) {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.makeMethodPublic("isEmpty", "()Z")) {
                        System.out.println("[agent] Fluid.isEmpty widened to public");
                        bytes = cf.toBytes();
                        widenedAccess = true;
                    }
                }
                if ("net/minecraft/world/level/pathfinder/WalkNodeEvaluator".equals(className)) {
                    ClassFile cf = ClassFile.parse(bytes);
                    if (cf.makeMethodPublic("getPathTypeFromState",
                            "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)"
                                    + "Lnet/minecraft/world/level/pathfinder/PathType;")) {
                        System.out.println("[agent] WalkNodeEvaluator.getPathTypeFromState widened to public");
                        bytes = cf.toBytes();
                        widenedAccess = true;
                    }
                }
            } catch (Throwable t) {
                System.out.println("[agent] widen " + className + " failed: " + t);
            }
            // 统一 classpath 后，mixin 类也可能由 system/app 加载；
            // 在网络加载这一层替换成已经改写好的字节（@Shadow/@Accessor/clear abstract）。
            // Fabric API 的 attachment 同步在 <clinit> 里直接读
            // ClientboundCustomPayloadPacket.MAX_PAYLOAD_SIZE；该 accessor 是
            // static 且目标是 private static final 常量，桥覆盖不到，直接写死同值。
            if ("net/fabricmc/fabric/mixin/attachment/ClientboundCustomPayloadPacketAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setIntReturn(
                            "getMaxPayloadSize", "()I", 1048576);
                    if (fixed != null) {
                        System.out.println("[agent] fabric accessor fixed: " + className);
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] fabric accessor fix failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/mixin/object/builder/DefaultAttributesAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setObjectHookReturn(
                            "getRegistry", "()Ljava/util/Map;",
                            "mcbridge/agent/Hook", "getDefaultAttributesRegistry", "()Ljava/lang/Object;",
                            "java/util/Map");
                    if (fixed != null) {
                        System.out.println("[agent] fabric accessor fixed: " + className);
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] default attributes accessor fix failed: " + t);
                }
            }
            if ("net/fabricmc/fabric/mixin/registry/sync/BuiltInRegistriesAccessor"
                    .equals(className)) {
                try {
                    byte[] fixed = ClassFile.parse(bytes).setObjectHookReturn(
                            "getWRITABLE_REGISTRY", "()Lnet/minecraft/core/WritableRegistry;",
                            "mcbridge/agent/Hook", "getBuiltinWritableRegistry", "()Ljava/lang/Object;",
                            "net/minecraft/core/WritableRegistry");
                    if (fixed != null) {
                        System.out.println("[agent] fabric accessor fixed: " + className);
                        return fixed;
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] writable registry accessor fix failed: " + t);
                }
            }
            byte[] mixinPatch = ModLoader.mixinPatch(className.replace('/', '.'));
            if (mixinPatch != null) {
                // mixinPatch 是在 AW 规则登记前生成的；这里补一次，否则同时
                // 被 mixin 和构造器访问的类会带着原始 private 构造器进 JVM。
                try {
                    java.util.List<String[]> aw = ModLoader.awRulesFor(className);
                    if (!aw.isEmpty()) {
                        ClassFile cf = ClassFile.parse(mixinPatch);
                        cf.applyAccessWidener(aw);
                        cf.makeConstructorsPublic();
                        mixinPatch = cf.toBytes();
                    }
                } catch (Throwable t) {
                    System.out.println("[agent] mixinPatch AW " + className + " failed: " + t);
                }
                return mixinPatch;
            }
            boolean isMain = "net/minecraft/client/main/Main".equals(className);
            // 注册窗口：BuiltInRegistries.bootStrap() 的入口。
            // 这时所有注册表都已建好、还没 freeze，是模组初始化唯一安全的位置。
            boolean isRegistryWindow =
                    "net/minecraft/core/registries/BuiltInRegistries".equals(className);
            boolean isMappedRegistry = "net/minecraft/core/MappedRegistry".equals(className);
            boolean isHolderRef = "net/minecraft/core/Holder$Reference".equals(className);
            boolean isAttributeInstance =
                    "net/minecraft/world/entity/ai/attributes/AttributeInstance".equals(className);
            // 资源包挂载点：客户端的资源包仓库在 Minecraft 构造里就 reload 一次。
            boolean isPackRepo =
                    "net/minecraft/server/packs/repository/PackRepository".equals(className);
            // 客户端入口时机：Minecraft 构造器尾部，实例字段和窗口都已经就绪。
            // 纯 client 模组（Sodium）不能放在注册窗口跑，否则 getWindow() 是 null。
            boolean isMinecraftInit = "net/minecraft/client/Minecraft".equals(className);
            boolean isLevelRenderer = "net/minecraft/client/renderer/LevelRenderer".equals(className);
            boolean isChunkSectionsToRender =
                    "net/minecraft/client/renderer/chunk/ChunkSectionsToRender".equals(className);
            boolean isBlockStateGuard =
                    "net/minecraft/world/level/block/Block".equals(className);
            boolean isEntityId =
                    "net/minecraft/world/entity/Entity".equals(className);
            List<String[]> specs = ModLoader.specsFor(className);
            List<String[]> redirects = ModLoader.redirectsFor(className);
            List<String[]> modifyArgs = ModLoader.modifyArgsFor(className);
            List<String[]> fieldRedirects = ModLoader.fieldRedirectsFor(className);
            List<String[]> interfaceBridges = ModLoader.interfaceBridgesFor(className);
            List<String> extraInterfaces = ModLoader.extraInterfaces(className.replace('/', '.'));
            if (!isMain && !isRegistryWindow && !isMappedRegistry && !isHolderRef && !isAttributeInstance && !isPackRepo && !isMinecraftInit && !isLevelRenderer
                    && !isChunkSectionsToRender && !isBlockStateGuard && !isEntityId
                    && specs.isEmpty()
                    && redirects.isEmpty() && modifyArgs.isEmpty() && fieldRedirects.isEmpty()
                    && interfaceBridges.isEmpty() && extraInterfaces.isEmpty()) {
                return (widenedAccess || atApplied) ? bytes : null;
            }
            try {
                byte[] cur = bytes;
                if (isLevelRenderer && ModLoader.hasMixinFrom("sodium")) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean replaced = cf.overrideMethodBodyWithStaticCall(
                            "prepareChunkRenders",
                            "(Lorg/joml/Matrix4fc;Z)Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;",
                            "mcbridge/agent/Hook", "sodiumPrepareChunkRenders",
                            "(Ljava/lang/Object;Ljava/lang/Object;Z)Ljava/lang/Object;");
                    if (replaced) {
                        cur = cf.toBytes();
                        System.out.println("[agent] LevelRenderer#prepareChunkRenders -> Sodium renderer");
                    }
                }
                if (isChunkSectionsToRender && ModLoader.hasMixinFrom("sodium")) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean widened = cf.makeMethodPublic("<init>",
                            "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;I)V");
                    if (widened) {
                        cur = cf.toBytes();
                        System.out.println("[agent] ChunkSectionsToRender.<init> widened to public");
                    }
                }
                for (String itf : extraInterfaces) {
                    ClassFile cf = ClassFile.parse(cur);
                    cur = cf.addInterface(itf.replace('.', '/'));
                    System.out.println("[agent] extra interface " + itf + " added to " + className);
                }
                for (String[] bridge : interfaceBridges) {
                    ClassFile cf = ClassFile.parse(cur);
                    cur = cf.addInterface(bridge[0]);
                    cur = ClassFile.parse(cur).addMixinInterfaceBridge(bridge[2], bridge[3], bridge[1]);
                    System.out.println("[agent] interface bridge " + bridge[0].replace('/', '.')
                            + "#" + bridge[2] + bridge[3] + " added to " + className);
                }
                if ("net/minecraft/client/resources/model/geometry/BakedQuad".equals(className)) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean any = false;
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getSprite", "()Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;",
                            "mcbridge/agent/Hook", "bakedQuadSprite",
                            "(Ljava/lang/Object;)Ljava/lang/Object;");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getTintIndex", "()I",
                            "mcbridge/agent/Hook", "bakedQuadTintIndex", "(Ljava/lang/Object;)I");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getLightEmission", "()I",
                            "mcbridge/agent/Hook", "bakedQuadLightEmission", "(Ljava/lang/Object;)I");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getLightFace", "()Lnet/minecraft/core/Direction;",
                            "mcbridge/agent/Hook", "bakedQuadDirection",
                            "(Ljava/lang/Object;)Ljava/lang/Object;");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getFlags", "()I",
                            "mcbridge/agent/Hook", "bakedQuadFlags", "(Ljava/lang/Object;)I");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getNormalFace",
                            "()Lnet/caffeinemc/mods/sodium/client/model/quad/properties/ModelQuadFacing;",
                            "mcbridge/agent/Hook", "bakedQuadNormalFace",
                            "(Ljava/lang/Object;)Ljava/lang/Object;");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getFaceNormal", "()I",
                            "mcbridge/agent/Hook", "bakedQuadFaceNormal", "(Ljava/lang/Object;)I");
                    any |= cf.overrideMethodBodyWithStaticCall(
                            "sodium$getMaxLightQuad", "(I)I",
                            "mcbridge/agent/Hook", "bakedQuadMaxLight", "(Ljava/lang/Object;I)I");
                    if (any) {
                        cur = cf.toBytes();
                        System.out.println("[agent] BakedQuad accessors -> target fields");
                    }
                }
                if ("net/minecraft/world/level/chunk/PalettedContainer".equals(className)) {                    ClassFile cf = ClassFile.parse(cur);
                    boolean replaced = cf.overrideMethodBodyWithStaticCall(
                            "sodium$unpack", "([Ljava/lang/Object;)V",
                            "mcbridge/agent/Hook", "unpackPalettedContainer",
                            "(Ljava/lang/Object;[Ljava/lang/Object;)V");
                    if (replaced) {
                        cur = cf.toBytes();
                        System.out.println("[agent] PalettedContainer.sodium$unpack -> direct target data");
                    }
                    ClassFile cf2 = ClassFile.parse(cur);
                    boolean replaced2 = cf2.overrideMethodBodyWithStaticCall(
                            "sodium$unpack", "([Ljava/lang/Object;IIIIII)V",
                            "mcbridge/agent/Hook", "unpackPalettedContainerRange",
                            "(Ljava/lang/Object;[Ljava/lang/Object;IIIIII)V");
                    if (replaced2) {
                        cur = cf2.toBytes();
                        System.out.println("[agent] PalettedContainer.sodium$unpack(bounds) -> direct target data");
                    }
                }
                if (isMain) {
                    byte[] out = ClassFile.parse(cur).injectHead(
                            "main", "([Ljava/lang/String;)V",
                            "agent:Main.main",
                            "mcbridge/agent/Hook", "record", "(Ljava/lang/String;)V");
                    if (out == null) {
                        System.out.println("[agent] method main not found, left untouched");
                    } else {
                        System.out.println("[agent] injected Main.main  " + cur.length + " -> " + out.length
                                + " bytes (+" + (out.length - cur.length) + ")");
                        cur = out;
                    }
                }
                if (isMinecraftInit && !Boolean.getBoolean("mcbridge.meta.skip.minecraft.inject")) {
                    // 构造器 26.3 的偏移 578：options 已赋值，debugEntries 即将 new。
                    // 必须赶在 DebugScreenEntryList 构造里的 rebuildCurrentList 之前跑
                    // Sodium 的 client 入口；否则 Sodium 的 config mixin 会先初始化
                    // PlatformRuntimeInformation，线程上下文还是 system loader，服务
                    // 发现失败后这个类就永久处于 erroneous 状态。
                    byte[] outEarly = ClassFile.parse(cur).injectAtOffsets(
                            "<init>", "(Lnet/minecraft/client/main/GameConfig;)V",
                            new int[]{578},
                            "agent:client-init",
                            "mcbridge/agent/Hook", "record", "(Ljava/lang/String;)V", false);
                    if (outEarly != null) {
                        System.out.println("[agent] injected Minecraft.<init> @578 (before debugEntries)  "
                                + cur.length + " -> " + outEarly.length);
                        cur = outEarly;
                    } else {
                        System.out.println("[agent] Minecraft.<init> @578 not found, fallback to TAIL");
                    }
                    // 兜底：如果偏移点变了，至少构造器结束时还能跑一次。
                    byte[] out = ClassFile.parse(cur).injectTail(
                            "<init>", "(Lnet/minecraft/client/main/GameConfig;)V",
                            "agent:client-init",
                            "mcbridge/agent/Hook", "record", "(Ljava/lang/String;)V");
                    if (out == null) {
                        System.out.println("[agent] Minecraft.<init> tail point missing");
                    } else {
                        System.out.println("[agent] injected Minecraft.<init> TAIL  "
                                + cur.length + " -> " + out.length
                                + " bytes (+" + (out.length - cur.length) + ")");
                        cur = out;
                    }
                }
                // injectHead 是纯函数：每注入一次都得重新 parse 上一版结果，否则前一次白干
                for (String[] s : specs) {
                    ClassFile cf = ClassFile.parse(cur);
                    String at = s[3] == null ? "HEAD" : s[3].toUpperCase();
                    // 第五项是 passThis：只有需要同步 @Shadow 字段的钩子才带 aload_0。
                    // 静态目标方法没有 this，注册阶段就已经拦掉了。
                    boolean passThis = s.length > 4 && "1".equals(s[4]);
                    boolean cancel = s.length > 9 && "1".equals(s[9]);
                    boolean returnable = s.length > 10 && "1".equals(s[10]);
                    boolean argsMode = s.length > 12 && "1".equals(s[12]);
                    String hookName = passThis ? "recordCall" : "record";
                    String hookDesc = passThis
                            ? "(Ljava/lang/String;Ljava/lang/Object;)V"
                            : "(Ljava/lang/String;)V";
                    byte[] out;
                    if ("RETURN".equals(at) || "INVOKE".equals(at) || "FIELD".equals(at)) {
                        java.util.List<Integer> offs;
                        if ("RETURN".equals(at)) {
                            offs = new java.util.ArrayList<>();
                            for (int[] ins : cf.instructions(s[0], s[1])) {
                                if (ins[1] >= 0xAC && ins[1] <= 0xB1) {
                                    offs.add(ins[0]);
                                }
                            }
                        } else if ("FIELD".equals(at)) {
                            offs = cf.fieldOffsets(s[0], s[1], s[5], s[6], s[7]);
                        } else {
                            offs = cf.invokeOffsets(s[0], s[1], s[5], s[6], s[7]);
                        }
                        if (offs.isEmpty()) {
                            out = null;
                        } else {
                            int ordinal = s.length > 8 && s[8] != null ? Integer.parseInt(s[8]) : -1;
                            byte[] injected = null;
                            if (ordinal >= 0 && ordinal >= offs.size()) {
                                System.out.println("[agent] " + className + "#" + s[0]
                                        + " @At(" + at + ") ordinal=" + ordinal
                                        + " 超出匹配数 " + offs.size());
                            } else {
                                java.util.List<Integer> picked = ordinal < 0
                                        ? offs : java.util.List.of(offs.get(ordinal));
                                int[] arr = picked.stream().mapToInt(Integer::intValue).toArray();
                                injected = cf.injectAtOffsets(s[0], s[1], arr, s[2],
                                        "mcbridge/agent/Hook", hookName, hookDesc, passThis);
                            }
                            out = injected;
                        }
                    } else if ("TAIL".equals(at)) {
                        out = passThis
                                ? cf.injectTailWithThis(s[0], s[1], s[2],
                                        "mcbridge/agent/Hook", hookName, hookDesc)
                                : cf.injectTail(s[0], s[1], s[2],
                                        "mcbridge/agent/Hook", hookName, hookDesc);
                    } else {
                        if (cancel) {
                            out = returnable
                                    ? cf.injectHeadReturnable(s[0], s[1], s[2], passThis)
                                    : argsMode
                                    ? cf.injectHeadCancelArgs(s[0], s[1], s[2], passThis)
                                    : cf.injectHeadCancel(s[0], s[1], s[2], passThis);
                        } else {
                            out = passThis
                                    ? cf.injectHeadWithThis(s[0], s[1], s[2],
                                            "mcbridge/agent/Hook", hookName, hookDesc)
                                    : cf.injectHead(s[0], s[1], s[2],
                                            "mcbridge/agent/Hook", hookName, hookDesc);
                        }
                    }
                    if (out == null) {
                        System.out.println("[agent] mixin point missing: " + className + "#" + s[0] + s[1]);
                    } else {
                        System.out.println("[agent] injected " + className + "#" + s[0] + " "
                                + at + "  " + cur.length + " -> " + out.length);
                        cur = out;
                    }
                }
                // @Redirect：往被注入的类自己身上追加一个 static 桥方法，然后
                // 把目标方法里的那条 invoke 换成 invokestatic 桥（字节数不变）。
                for (String[] r : redirects) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean staticTarget = cf.hasStaticInvoke(r[0], r[1], r[3], r[4], r[5]);
                    String bridgeName = staticTarget
                            ? cf.addStaticRedirectBridge(r[2], r[5])
                            : cf.addRedirectBridge(r[2], r[3], r[5]);
                    String bridgeDesc = staticTarget
                            ? r[5]
                            : "(L" + r[3] + ";" + r[5].substring(1);
                    int n = cf.redirectInvoke(r[0], r[1], r[3], r[4], r[5], bridgeName, bridgeDesc);
                    if (n == 0) {
                        System.out.println("[agent] @Redirect call not found: " + className
                                + "#" + r[0] + " -> " + r[3] + "." + r[4] + r[5]);
                    } else {
                        byte[] out = cf.toBytes();
                        System.out.println("[agent] redirected " + n + " call(s) in " + className
                                + "#" + r[0] + " -> " + r[3] + "." + r[4] + r[5]
                                + (staticTarget ? " (static)" : ""));
                        cur = out;
                    }
                }
                // @Redirect(FIELD)：读->getfield 换桥；写->putfield 换桥（处理方法自己写字段）。
                for (String[] r : fieldRedirects) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean write = r.length > 7 && "put".equals(r[7]);
                    String bridgeName;
                    String bridgeDesc;
                    int n;
                    if (write) {
                        bridgeName = cf.addRedirectBridge(r[2], r[3], "(" + r[5] + ")V");
                        bridgeDesc = "(L" + r[3] + ";" + r[5] + ")V";
                        n = cf.redirectFieldPut(r[0], r[1], r[3], r[4], r[5],
                                bridgeName, bridgeDesc);
                    } else {
                        bridgeName = cf.addRedirectBridge(r[2], r[3], "()" + r[5]);
                        bridgeDesc = "(L" + r[3] + ";)" + r[5];
                        n = cf.redirectFieldGet(r[0], r[1], r[3], r[4], r[5],
                                bridgeName, bridgeDesc);
                    }
                    if (n == 0) {
                        System.out.println("[agent] @Redirect(FIELD) not found: " + className
                                + "#" + r[0] + " -> " + r[3] + "." + r[4] + ":" + r[5]
                                + " (" + (write ? "write" : "read") + ")");
                    } else {
                        byte[] out = cf.toBytes();
                        System.out.println("[agent] redirected " + n + " field "
                                + (write ? "write(s)" : "read(s)") + " in "
                                + className + "#" + r[0] + " -> " + r[3] + "." + r[4] + ":" + r[5]);
                        cur = out;
                    }
                }
                // @ModifyArg：桥改掉一个参数后再调用原方法，调用点同样只换 invoke。
                for (String[] m : modifyArgs) {
                    ClassFile cf = ClassFile.parse(cur);
                    boolean staticTarget = cf.hasStaticInvoke(m[0], m[1], m[3], m[4], m[5]);
                    String bridgeName = cf.addModifyArgBridge(m[2], m[3], m[4], m[5],
                            Integer.parseInt(m[6]), staticTarget);
                    String bridgeDesc = staticTarget
                            ? m[5]
                            : "(L" + m[3] + ";" + m[5].substring(1);
                    int n = cf.redirectInvoke(m[0], m[1], m[3], m[4], m[5], bridgeName, bridgeDesc);
                    if (n == 0) {
                        System.out.println("[agent] @ModifyArg call not found: " + className
                                + "#" + m[0] + " -> " + m[3] + "." + m[4] + m[5]);
                    } else {
                        byte[] out = cf.toBytes();
                        System.out.println("[agent] modified arg " + m[6] + " of " + n
                                + " call(s) in " + className + "#" + m[0] + " -> "
                                + m[3] + "." + m[4] + m[5] + (staticTarget ? " (static)" : ""));
                        cur = out;
                    }
                }
                // 注册窗口。放在 specs 之后注入，是因为 injectHead 插在偏移 0：
                // 后注的那条反而排在前面，而 startAll 必须先于模组自己的注册 mixin 跑。
                // 注册窗口无条件注入：BuiltInRegistries 可能在扫描模组的过程中
                // 就被类校验提前载入，那时 ENTRIES 还没填完。入口本身在
                // bootStrap() 执行时才跑，届时 ENTRIES 已经稳定；没有模组时
                // startAll() 只是打一行 0 mods，不会产生副作用。
                //
                // 时机改到 bootStrap() 的尾部：freeze/validate 已经跑完，
                // Holder.Reference 已经绑定，暮色森林读 max_health 不会再 unbound。
                // 代价是注册表已经 frozen；用 MappedRegistry.validateWrite 的空化
                // 把 frozen 守卫绕开，register/createIntrusiveHolder 仍能写。
                // 把 MappedRegistry 的 frozen 写守卫空化：bootStrap 结束后才跑
                // startAll，注册表已经 frozen，但底层 map 仍是可写的 HashMap。
                // 只取消 validateWrite 里的 frozen 检查，不动别的方法。
                if (isAttributeInstance) {
                    byte[] out = ClassFile.parse(cur).injectHeadLoadLocal(
                            "<init>", "(Lnet/minecraft/core/Holder;Ljava/util/function/Consumer;)V",
                            1, "agent:log-holder",
                            "mcbridge/agent/Hook", "logHolder",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out != null) {
                        cur = out;
                        System.out.println("[agent] AttributeInstance holder probe installed");
                    }
                }
                if (isHolderRef) {
                    byte[] out = ClassFile.parse(cur).injectHeadWithThis(
                            "value", "()Ljava/lang/Object;",
                            "agent:resolve-holder",
                            "mcbridge/agent/Hook", "resolveHolderProbe",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out == null) {
                        System.out.println("[agent] Holder.Reference.value() missing");
                    } else {
                        cur = out;
                        System.out.println("[agent] Holder.Reference unbound resolver installed");
                    }
                }
                if (isMappedRegistry) {
                    byte[] out = ClassFile.parse(cur).injectHeadCancel(
                            "validateWrite", "()V",
                            "agent:always-cancel:validateWrite0", false);
                    if (out == null) {
                        System.out.println("[agent] MappedRegistry.validateWrite() missing");
                    } else {
                        byte[] out2 = ClassFile.parse(out).injectHeadCancel(
                                "validateWrite", "(Lnet/minecraft/resources/ResourceKey;)V",
                                "agent:always-cancel:validateWrite1", false);
                        if (out2 == null) {
                            System.out.println("[agent] MappedRegistry.validateWrite(ResourceKey) missing");
                        } else {
                            System.out.println("[agent] MappedRegistry write guard disabled");
                            cur = out2;
                        }
                    }
                    byte[] out3 = ClassFile.parse(cur).injectHeadWithThis(
                            "createIntrusiveHolder",
                            "(Ljava/lang/Object;)Lnet/minecraft/core/Holder$Reference;",
                            "agent:ensure-intrusive",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out3 != null) {
                        cur = out3;
                        System.out.println("[agent] MappedRegistry intrusive holder guard patched");
                    }
                    byte[] out4 = ClassFile.parse(cur).injectHeadWithThis(
                            "freeze", "()Lnet/minecraft/core/Registry;",
                            "agent:bind-freeze",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out4 != null) {
                        cur = out4;
                        System.out.println("[agent] MappedRegistry freeze holder binder patched");
                    }
                }
                if (isEntityId) {
                    byte[] out = ClassFile.parse(cur).injectHeadWithThis(
                            "getId", "()I",
                            "agent:entity-id",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out == null) {
                        System.out.println("[agent] Entity.getId guard point missing");
                    } else {
                        cur = out;
                        System.out.println("[agent] Entity.getId zero-id guard patched");
                    }
                }
                if (isRegistryWindow) {
                    byte[] out = ClassFile.parse(cur).injectHead(
                            "freeze", "()V",
                            "agent:registry-window",
                            "mcbridge/agent/Hook", "metaMain", "(Ljava/lang/String;)V");
                    if (out == null) {
                        System.out.println("[agent] registry window point missing");
                    } else {
                        System.out.println("[agent] injected registry window  "
                                + cur.length + " -> " + out.length);
                        cur = out;
                        try {
                            String dumpDir = System.getProperty("mcbridge.dumpDir");
                            if (dumpDir != null) {
                                java.nio.file.Files.write(java.nio.file.Path.of(
                                        dumpDir, "patched-BuiltInRegistries.class"), cur);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (isPackRepo) {
                    // reload() 的第一条指令。它紧接着就把私有 sources 里的
                    // RepositorySource 全部问一遍，所以必须抢在它体内把我们的
                    // source 塞进去，这一轮才扫得到。reload() 是实例方法，
                    // 注入序列要多带一个 aload_0 才能拿到 repo 本身。
                    byte[] out = ClassFile.parse(cur).injectHeadWithThis(
                            "reload", "()V",
                            "agent:pack-reload",
                            "mcbridge/agent/Hook", "recordCall",
                            "(Ljava/lang/String;Ljava/lang/Object;)V");
                    if (out == null) {
                        System.out.println("[agent] pack reload point missing");
                    } else {
                        System.out.println("[agent] injected pack reload  "
                                + cur.length + " -> " + out.length);
                        cur = out;
                    }
                }
                byte[] publicBytes = ClassFile.makeClassPublic(cur);
                if (className.contains("PalettedContainer$Data")
                        || className.contains("BakedSheetGlyph")) {
                    System.out.println("[agent] widen " + className + " cur=" + cur.length
                            + " publicChanged=" + (publicBytes != cur));
                }
                if (publicBytes == cur && cur == bytes && !widenedAccess && !atApplied) {
                    return null;
                }
                if (publicBytes != cur) {
                    dump(className, publicBytes);
                    selfCheck(className, publicBytes);
                }
                return publicBytes;
            } catch (Throwable t) {
                System.out.println("[agent] injection failed on " + className + ": " + t);
                return null;
            }
        }

        /**
         * Fabric 的 CreativeModeInventoryScreenMixin / FabricCreativeGuiComponents
         * 在 getPage(CreativeModeTab) 里直接 checkcast 到 FabricCreativeModeTabImpl。
         * CreativeModeTab 没织入接口时，这里改成 Hook 的弱表查询。
         */
        private byte[] patchCreativeGetPage(byte[] bytes) {
            try {
                ClassFile cf = ClassFile.parse(bytes);
                int changed = 0;
                for (String[] m : cf.methods()) {
                    if (!"getPage".equals(m[0])
                            || !"(Lnet/minecraft/world/item/CreativeModeTab;)I".equals(m[1])) {
                        continue;
                    }
                    int casts = cf.clearCheckcast(m[0], m[1],
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl");
                    int frames = cf.retargetStackMapClass(m[0], m[1],
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl",
                            "net/minecraft/world/item/CreativeModeTab");
                    String bridge = cf.addStaticRedirectBridge(
                            "mcbridge:tab-get-page",
                            "(Lnet/minecraft/world/item/CreativeModeTab;)I");
                    int calls = cf.redirectInvoke(m[0], m[1],
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl",
                            "fabric_getPage", "()I",
                            bridge, "(Lnet/minecraft/world/item/CreativeModeTab;)I");
                    changed += casts + frames + calls;
                }
                if (changed > 0) {
                    byte[] out = cf.toBytes();
                    System.out.println("[agent] creative getPage bridged in "
                            + bytes.length + " -> " + out.length);
                    return out;
                }
            } catch (Throwable t) {
                System.out.println("[agent] creative getPage bridge failed: " + t);
            }
            return bytes;
        }

        /**
         * CreativeModeTabsMixin 生成的 paginateTabs 会 checkcast 到
         * FabricCreativeModeTabImpl 再调用 fabric_setPage/getPage。
         * CreativeModeTab 若在 agent 注册前就已加载，接口补不上；这里直接
         * 把这三个调用点改成 Hook 桥，避免打开创造物品栏时 ClassCastException。
         */
        private byte[] patchCreativeTabsPaginate(byte[] bytes) {
            try {
                ClassFile cf = ClassFile.parse(bytes);
                for (String[] m : cf.methods()) {
                    String name = m[0];
                    if (!name.endsWith("$paginateTabs")) {
                        continue;
                    }
                    String desc = m[1];
                    int casts = cf.clearCheckcast(name, desc,
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl");
                    int frames = cf.retargetStackMapClass(name, desc,
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl",
                            "net/minecraft/world/item/CreativeModeTab");
                    int casts2 = cf.clearCheckcast(name, desc,
                            "net/fabricmc/fabric/mixin/creativetab/CreativeModeTabAccessor");
                    int frames2 = cf.retargetStackMapClass(name, desc,
                            "net/fabricmc/fabric/mixin/creativetab/CreativeModeTabAccessor",
                            "net/minecraft/world/item/CreativeModeTab");
                    String setBridge = cf.addStaticRedirectBridge(
                            "mcbridge:tab-set-page",
                            "(Lnet/minecraft/world/item/CreativeModeTab;I)V");
                    int setCalls = cf.redirectInvoke(name, desc,
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl",
                            "fabric_setPage", "(I)V",
                            setBridge, "(Lnet/minecraft/world/item/CreativeModeTab;I)V");
                    String getBridge = cf.addStaticRedirectBridge(
                            "mcbridge:tab-get-page",
                            "(Lnet/minecraft/world/item/CreativeModeTab;)I");
                    int getCalls = cf.redirectInvoke(name, desc,
                            "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl",
                            "fabric_getPage", "()I",
                            getBridge, "(Lnet/minecraft/world/item/CreativeModeTab;)I");
                    String rowBridge = cf.addStaticRedirectBridge(
                            "mcbridge:tab-set-row",
                            "(Lnet/minecraft/world/item/CreativeModeTab;Lnet/minecraft/world/item/CreativeModeTab$Row;)V");
                    String rowDesc = "(Lnet/minecraft/world/item/CreativeModeTab$Row;)V";
                    int rowCalls = cf.redirectInvoke(name, desc,
                            "net/fabricmc/fabric/mixin/creativetab/CreativeModeTabAccessor",
                            "setRow", rowDesc,
                            rowBridge,
                            "(Lnet/minecraft/world/item/CreativeModeTab;Lnet/minecraft/world/item/CreativeModeTab$Row;)V");
                    String columnBridge = cf.addStaticRedirectBridge(
                            "mcbridge:tab-set-column",
                            "(Lnet/minecraft/world/item/CreativeModeTab;I)V");
                    int columnCalls = cf.redirectInvoke(name, desc,
                            "net/fabricmc/fabric/mixin/creativetab/CreativeModeTabAccessor",
                            "setColumn", "(I)V",
                            columnBridge, "(Lnet/minecraft/world/item/CreativeModeTab;I)V");
                    if (casts + setCalls + getCalls + rowCalls + columnCalls > 0) {
                        byte[] out = cf.toBytes();
                        System.out.println("[agent] CreativeModeTabs paginate bridged: casts="
                                + casts + "/" + casts2 + " frames=" + frames + "/" + frames2
                                + " set=" + setCalls + " get=" + getCalls
                                + " row=" + rowCalls + " column=" + columnCalls
                                + "  " + bytes.length + " -> " + out.length);
                        return out;
                    }
                }
            } catch (Throwable t) {
                System.out.println("[agent] CreativeModeTabs paginate bridge failed: " + t);
            }
            return bytes;
        }

        /**
         * 给 EntityRenderState 补 FabricRenderState 的四个方法。
         * 只做方法链接与语义等价，不替换 Fabric 的 mixin；如果 mixin 后来生效，
         * 它会因为方法已存在而跳过，不会重复注入。
         */
        private byte[] patchEntityRenderState(byte[] bytes) {
            try {
                ClassFile cf = ClassFile.parse(bytes);
                byte[] cur = cf.addInterface(
                        "net/fabricmc/fabric/api/client/rendering/v1/FabricRenderState");
                boolean changed = cur != bytes;
                ClassFile editor = ClassFile.parse(cur);
                changed |= editor.addHookDelegateMethodIfMissing(
                        "setData",
                        "(Lnet/fabricmc/fabric/api/client/rendering/v1/RenderStateDataKey;Ljava/lang/Object;)V",
                        "renderStateSetData",
                        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V");
                changed |= editor.addHookDelegateMethodIfMissing(
                        "getData",
                        "(Lnet/fabricmc/fabric/api/client/rendering/v1/RenderStateDataKey;)Ljava/lang/Object;",
                        "renderStateGetData",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                changed |= editor.addHookDelegateMethodIfMissing(
                        "getDataOrDefault",
                        "(Lnet/fabricmc/fabric/api/client/rendering/v1/RenderStateDataKey;Ljava/lang/Object;)Ljava/lang/Object;",
                        "renderStateGetDataOrDefault",
                        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                changed |= editor.addHookDelegateMethodIfMissing(
                        "clearExtraData", "()V",
                        "renderStateClearData", "(Ljava/lang/Object;)V");
                if (!changed) {
                    return bytes;
                }
                byte[] out = editor.toBytes();
                System.out.println("[agent] EntityRenderState FabricRenderState bridge  "
                        + bytes.length + " -> " + out.length);
                return out;
            } catch (Throwable t) {
                System.out.println("[agent] EntityRenderState bridge failed: " + t);
                return bytes;
            }
        }

        /** 只有 Fabric API 在场时才给 CreativeModeTab 补 Fabric 接口；纯 Neo 模式不能补。 */
        static boolean hasFabricCreativeTab() {
            return hasFabricClass(
                    "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl.class");
        }

        /** 资源可见性检查：不初始化类，也不假设 agent 自己的 loader。 */
        static boolean hasFabricClass(String resource) {
            return ClassLoader.getSystemResource(resource) != null
                    || Agent.class.getClassLoader() != null
                    && Agent.class.getClassLoader().getResource(resource) != null;
        }

        static byte[] patchCreativeModeTab(byte[] bytes) {
            try {
                ClassFile cf = ClassFile.parse(bytes);
                byte[] cur = cf.addInterface(
                        "net/fabricmc/fabric/impl/creativetab/FabricCreativeModeTabImpl");
                boolean changed = cur != bytes;
                ClassFile editor = ClassFile.parse(cur);
                changed |= editor.addHookDelegateMethodIfMissing(
                        "fabric_getPage", "()I",
                        "renderTabGetPage", "(Ljava/lang/Object;)I");
                changed |= editor.addIntSetterIfMissing(
                        "fabric_setPage", "renderTabSetPage");
                if (!changed) {
                    return bytes;
                }
                byte[] out = editor.toBytes();
                System.out.println("[agent] CreativeModeTab FabricCreativeModeTabImpl bridge  "
                        + bytes.length + " -> " + out.length);
                return out;
            } catch (Throwable t) {
                System.out.println("[agent] CreativeModeTab bridge failed: " + t);
                return bytes;
            }
        }

        /** 在同一个 JVM 里先定义一遍，用来分辨"字节不合法"和"进 JVM 的路径不同"。 */
        private void selfCheck(String className, byte[] bytes) {
            try {
                new SelfLoader().define(className.replace('/', '.'), bytes);
                System.out.println("[agent] selfcheck " + className + ": DEFINE OK");
            } catch (Throwable t) {
                System.out.println("[agent] selfcheck " + className + ": "
                        + t.getClass().getSimpleName() + " -> " + t.getMessage());
            }
        }

        static final class SelfLoader extends ClassLoader {
            SelfLoader() {
                super(ClassLoader.getPlatformClassLoader());
            }

            void define(String name, byte[] bytes) {
                defineClass(name, bytes, 0, bytes.length);
            }
        }

        /** 把真正交给 JVM 的字节落盘，出 ClassFormatError 时才能拿真数据复现。 */
        private void dump(String className, byte[] bytes) {
            try {
                String dir = System.getProperty("mcbridge.dump");
                if (dir == null) {
                    return;
                }
                java.nio.file.Path p = java.nio.file.Paths.get(dir, className + ".class");
                java.nio.file.Files.createDirectories(p.getParent());
                java.nio.file.Files.write(p, bytes);
            } catch (Throwable ignored) {
            }
        }
    }
}


