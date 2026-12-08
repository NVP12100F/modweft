# 架构

ModWeft 的全部工作发生在**类加载**这一层。它不启动 Fabric 的 `Knot`，也不启动 Forge 的 `ModLauncher`；它把自己挂在 `-javaagent` 上，抢在 `net.minecraft.client.main.Main` 之前接管，然后按需改写随后加载的类。

> **2026-12-08 路线更新：** 同进程混装的目标改为 **neutral host + loader adapter**。Fabric Loader 与 NeoForge FML 都作为 adapter 嵌入 ModWeft，而不是让任一官方 Loader 当宿主。完整设计、五个硬约束、Phase 0 结论和后续阶段见 [META_LOADER.md](META_LOADER.md)。本文其余部分描述的是现有 ModWeft host 的实现，仍适用于原版 / NeoForge 方向；meta-loader 会复用其中的 `GameClassLoader`、`TransformerPipeline`、`UnifiedMixinService` 思路。

## 为什么不能"装三家加载器"

| 冲突点 | Fabric | Forge / NeoForge |
|---|---|---|
| 主类入口 | `KnotClient` 在 `Main` 之前接管 | `BootstrapLauncher` 在 `Main` 之前接管 |
| 类转换 | Mixin + 自定义 `ClassLoader` | `ModLauncher` 的 `ITransformationService` |
| 模组发现 | `fabric.mod.json` + entrypoint | `mods.toml` / `neoforge.mods.toml` + `@Mod` |
| 模块系统 | 不用 JPMS | 1.17+ 走 `--module-path` |

三者都在抢同一个"最先接管"的位置。可行的做法只有两种：**分进程/分实例**（各跑各的），或者**只保留一个接管者，自己补齐另外两家期望的运行时契约**。ModWeft 是后者。

## 启动时序

```text
java -javaagent:mcbridge-agent.jar=<modsDir> ...
  │
  ├─ premain
  │   ├─ appendToBootstrapClassLoaderSearch(mcbridge-stubs.jar)
  │   │     net.fabricmc.* / org.spongepowered.asm.* 对任何 loader 可见
  │   ├─ appendToSystemClassLoaderSearch(asm-*.jar, libs/*.jar)
  │   └─ addTransformer(MainTransformer)   ← 必须先装转换器，再扫模组
  │
  ├─ ModLoader.scan(modsDir)
  │   ├─ 识别每个 jar 的归属（fabric / forge / neoforge）
  │   ├─ 解析元数据、依赖、mixins.json、accesswidener
  │   └─ 建子加载器，读入口类（此时会触发类加载 → 转换器已经在位）
  │
  └─ Main.main
      ├─ 注册窗口：BuiltInRegistries.bootStrap
      ├─ 模组初始化：onInitialize / @Mod 构造器 / entrypoint
      └─ 客户端入口：Minecraft 构造器尾部
```

顺序不是风格问题。先扫模组后装转换器会出事：扫模组要加载处理类，类校验会顺手把 `MinecraftServer` 之类的目标类提前载进来，那时钩子还没登记，注入直接落空，后面只能拿到缓存过的原始类。

## 安装器

`installer/Program.cs` 是独立的 C# WinForms 程序，用 .NET Framework 4.x 的 `csc.exe` 编译成单个 `ModWeftInstaller.exe`。它不依赖 JDK、Python 或 `dotnet`，agent 和 stubs 以嵌入资源放在 exe 里。

安装流程：

1. 从 `<gameDir>\versions\*\*.json` 读取版本，默认选 `release` 或 `26.3`
2. 直接使用目标原版的 JSON 路径，不复制 JSON、不新建 `<版本>-modweft` 配置，也不复制版本 jar
3. 首次安装前把原 JSON 备份为 `<版本>.json.modweft.bak`；已有备份不覆盖
4. 保持 `id` 不变，遍历 `arguments.jvm`，移除所有指向 `mcbridge-agent` 的旧 javaagent 和旧的 `-Dmcbridge.gameDir`，再追加：
   - `-Dmcbridge.gameDir=<gameDir>`
   - `-javaagent:<gameDir>\mcbridge\mcbridge-agent.jar=<modsDir>`
5. 先把内嵌的 agent/stubs 解压到 `<gameDir>\mcbridge\`，再原子式写回 JSON；写 JSON 失败时提示关闭 Minecraft
6. 写 `mcbridge\install.json`（schema 2），记录 `versionId`、`jsonPath`、`gameDir`、`modsDir`、agent/stubs 路径和安装时间

`arguments.jvm` 的元素既可能是字符串，也可能是带 `rules`/`value` 的对象；安装器用 `JavaScriptSerializer` 反序列化后按 `object[]` 重新写回。`JavaScriptSerializer` 得到的数组是定长的，卸载时不能直接 `RemoveAt`，需要重建列表再赋值。

卸载只做三件事：从原版 JSON 移除 ModWeft 的 javaagent 与 `-Dmcbridge.gameDir`、删除 `<gameDir>\mcbridge\` 下的 agent/stubs/清单；原版版本配置、版本 jar 和模组目录都保留，避免误删用户数据。首次安装留下的 `.modweft.bak` 不自动恢复。

## 原版加载画面字标

正常启动不再创建独立窗口。ModWeft 直接画在 Minecraft 自己的 `LoadingOverlay` 上：

- `mcbridge.agent.mixin.LoadingOverlayMixin` 由 agent 自己的 `modweft_agent.mixins.json` 注册，用真实 Mixin 注入 `LoadingOverlay.<init>` TAIL（绑定实例）和 `extractRenderState` TAIL（原版画完后补字标）。
- 原版 `LoadingOverlay` 出现在资源重载完成前，`Minecraft.font` 还没有可用字形；直接 `text()` 会得到一排缺字方块。因此 `VanillaSplash` 从游戏 jar 的 `assets/minecraft/textures/font/ascii.png` 取 8×8 字模，按 6px 步进预生成 42×9 的 `ModWeft` PNG，再注册成 `modweft:early_wordmark` 动态纹理。
- 绘制走 `GuiGraphicsExtractor.blit`，2 倍放大为 84×18，水平居中，纵向在 `guiHeight*0.72` 附近；关闭线性过滤，保持像素边缘。读取 `LoadingOverlay.fadeOutStart` 计算 alpha，让字标跟随原版加载页一起淡出。
- 手改 `LoadingOverlay.extractRenderState` 的 StackMapTable 会把加载页整块变黑，这条路径已经删除；原版加载页只由 Mixin 处理。

旧的 Swing `JWindow` 代码仍保留在 `LoadingScreen`，默认关闭，用 `-Dmcbridge.splash=true` 可重新启用做对照调试；`-Dmcbridge.vanillaSplash=false` 可关闭原版字标。`-Dmcbridge.splash.hold=<ms>` / `-Dmcbridge.splash.fade=<ms>` 只影响旧 Swing 页。

## 转换器改写哪些类

转换器按类名分派，命中才改，未命中直接放行。主要靶点：

| 目标 | 做什么 |
|---|---|
| `net/minecraft/client/main/Main` | 接管入口，先跑加载器初始化再进原逻辑 |
| `net/minecraft/core/registries/BuiltInRegistries` | 在 `bootStrap()` 里插入注册窗口：注册表已建好、尚未 freeze，是模组注册唯一安全的位置 |
| `net/minecraft/client/Minecraft` | 构造器偏移 578 处插入客户端入口（`options` 已赋值、`DebugScreenEntryList` 尚未构造）；纯客户端模组不能放在注册窗口跑，那时 `getWindow()` 还是 null |
| `net/minecraft/client/gui/screens/TitleScreen` | 旧 Swing 加载页的退场信号（`agent:title-init`）；默认原版 overlay 路径不再依赖它 |
| `net/minecraft/world/entity/Entity` | 补 Fabric `AttachmentTarget` 的 `getAttached/setAttached/hasAttached`；把 `dimensions` 放宽为 public |
| `net/minecraft/world/level/block/entity/BlockEntity` | 补 `getRenderData()` 一类 Fabric 侧 default 方法 |
| `net/minecraft/world/level/levelgen/structure/StructureStart` | Access Widener：在类被解析成 final 之前放宽 |
| 各模组自己的 Mixin 处理类 | 解析注解，把 handler 注入目标方法 |
| 各模组入口类 | 按加载器类型补构造器/静态初始化调用 |

## 字节码工具：`bridgemap.ClassFile`

不依赖 ASM 做核心改写（ASM 只在运行期给 Sodium 之类自生成序列化的模组备用）。`ClassFile` 自己做常量池、方法体、分支偏移、异常表、LineNumberTable、StackMapTable 的解析与重写。

关键能力：

- `injectHead` / `injectTail` / `injectAtOffsets`：在方法头、尾、指定偏移插入调用
- `redirectInvoke`：把一条 `invokevirtual/static` 换成同描述符的静态桥，**字节数不变**，调用点偏移一个都不用动
- `redirectFieldGet/Put`：字段读写的桥接
- `addHookDelegateMethodIfMissing`：给类补一个转调 `Hook` 的新方法（用于 Fabric 的"加方法"型 Mixin）
- `overrideMethodBodyWithStaticCall`：整方法体替换成静态调用（用于暮色森林的区块预加载）
- `makeFieldPublic` / `patchBipush`：字段可见性、单个常量收窄
- `rewriteShadowMethod`：`@Shadow` 成员的访问改写

`@Redirect` 的桥必须和原调用同描述符：调用点只有 3 字节，直接把 `invoke` 换成 `invokestatic 桥`，参数打包全在桥里做。多一个字节都要重算整个方法的跳转和 StackMap。

## 真实 Mixin 接入

v0.1.3 起不再使用自研 Mixin 子集。`MixinBridge` 把真实 SpongePowered Mixin 0.8.7 作为**第二级 `ClassFileTransformer`** 接到 JVM：

```text
Agent.premain
  ├─ MixinBridge.Transformer 注册（先）
  ├─ MainTransformer 注册（后）
  └─ ModLoader.scan

MixinBridge.prepare()
  ├─ System.setProperty("mixin.service", ModWeftMixinService)
  ├─ System.setProperty("mixin.env.side", "CLIENT")
  ├─ MixinBootstrap.init()
  ├─ service.createTransformer() -> setActiveTransformer
  ├─ MixinExtrasBootstrap.init()
  ├─ MixinAnnotationCompatExtension 注册（priority 最高）
  └─ gotoPhase(DEFAULT)
```

每个模组的 `mixins.json` 由 `ModLoader` 解析后通过 `Mixins.addConfiguration` 注册；Mixin 处理类、目标类字节码由 `ModWeftMixinService` 接回 per-mod `URLClassLoader`。真实 Mixin 模式下 `ModLoader.registerRealMixins()` 不再执行旧的自研注入，避免重复注入。

### `ModWeftMixinService`

实现 `IClassProvider` / `IClassBytecodeProvider` / `IClassTracker` / `ITransformerProvider` / `IMixinAuditTrail`：

- `findClass`：优先 `ModLoader.mixinClassLoader(name)`，再上下文 loader、所有 mod loader、system；
- `getClassNode`：从 `ModLoader.mixinClassBytes` 或上下文 loader 读字节；
- `pushContextLoader/popContextLoader`：ThreadLocal 记录当前被 transform 的类加载器；
- `getClassRestrictions` 返回空串，避免合法包名被当成受限包；
- `registerInvalidClass` 静默，Mixin 准备阶段登记未加载 mixin 类属于正常行为。

### 兼容层

- `ModWeftGlobalPropertyService`：Mixin 自带的 `Blackboard` 依赖 LaunchWrapper / ModLauncher，ModWeft 都没有；用 `ConcurrentHashMap` 实现 `IGlobalPropertyService`，并通过 agent 的 `META-INF/services` 注册。
- ASM 版本：Mixin 通过 `org.objectweb.asm` 包的 `Implementation-Version` 探测版本；`pack_agent.py` 在 manifest 写入 `9.10.1`，否则合并后的 ASM 会被误判成 9.0 并拒绝 `JAVA_21`。
- `MixinAnnotationCompatExtension`：Mixin 0.8.7 的 `@Redirect.at()` / `@ModifyArg.at()` 是数组，ASM 把单元素数组读成 `List`；MixinExtras 0.5.4 的 factory wrapper 仍按单个 `AnnotationNode` 读取。扩展在 MixinExtras 的 preApply 之前把单元素数组折叠成单值，Mixin 自己读取时会再包回 List。
- 合成类：`@ModifyArgs` 生成 `org.spongepowered.asm.synthetic.args.Args$N`。JVM 不会为“找不到字节码”的类调用 transformer，因此 `MixinBridge` 在目标类转换后扫描 synthetic 引用，调用活动 transformer 的 `generateClass`，再用同包锚点 `SyntheticAnchor` 定义到 app loader。
- `CallbackInfo` 构造器：真实 Mixin 的构造器是 `(String, boolean)`，旧硬编码注入统一改走 `Hook.newCallbackInfo*` 工厂，避免 `NoSuchMethodError` 和栈帧顺序错误。

### 已实测语义

`@Inject`（HEAD/TAIL/RETURN/INVOKE/FIELD、cancellable、CallbackInfoReturnable）、`@Redirect`（方法/静态/字段）、`@ModifyArg`、`@ModifyVariable`、`@ModifyConstant`、`@ModifyArgs`、`@Shadow`、`@Accessor`、`@Invoker`、`@Overwrite`、构造器注入，以及 MixinExtras 0.5.4 的 `@WrapOperation`。证据见 `docs/EVIDENCE.md` 的 v0.1.3 一节。

回退开关：`-Dmcbridge.mixin=legacy` 回到旧自研路径；`-Dmcbridge.mixinextras=0` 关闭 MixinExtras 初始化。

## 三家的运行时契约怎么补

### Fabric

- `fabric.mod.json` 的 `entrypoints`（`main` / `client`）分别映射到注册窗口和客户端入口
- `net.fabricmc.api.ModInitializer`、`ClientModInitializer` 由 `fabricstub` 提供
- `accessWidener` 规则在类加载时应用（字段/方法可见性、类继承）
- `AttachmentTargetsMixin` 属于"加方法"型多目标 Mixin，注解管线不会合并新方法，所以在 `Entity` 上直接补方法，值存在 `Hook` 的弱引用表里
- `META-INF/jars/*.jar` 解包进模组自己的 classpath

### Forge

- `META-INF/mods.toml` + `@Mod` 注解定位入口；构造器参数按类型注入（`IEventBus`、`ModContainer`、`FMLModContainer` 等）
- `net.minecraftforge.*` 由 `forgeapi` 提供最小实现：`ForgeConfigSpec`（含 `ConfigValue.set`、`defineListAllowEmpty`）、事件总线、`FMLPaths`、能力接口子集
- `META-INF/jarjar/metadata.json` 的内层 jar 同样解包

### NeoForge

- `META-INF/neoforge.mods.toml` 走同一套解析，`modLoader="javafml"` 靠依赖里的 `modid="neoforge"` 区分
- 入口仍是 `@Mod`，事件总线按 NeoForge 的包名单独桩一套

## 桩（stubs）的边界

桩只提供**链接所需的最小表面**：类、方法签名、常量。它们不实现真实行为，行为由 `Hook` 在运行期补。

这条边界是刻意的：桩越多，越容易让模组"编译/加载通过但行为错"，而这类错误比 `NoClassDefFoundError` 难查得多。判断标准是——桩只做到"类能通过校验、方法能链接"，语义必须落到 `Hook` 或真实 Minecraft 调用上。

反面案例：给 `collective` 补一个空的 `BlockEvent$PortalSpawnEvent`，加载是过了，但事件对象没有真实 Forge 事件 ABI，运行到监听器时直接 `VerifyError: Bad type on operand stack`。空壳事件类不是兼容，是延迟爆炸。

## 资源与语言文件

`ResourcePackBridge` 把各模组的 `assets/`、`data/` 挂成虚拟资源包，在客户端资源仓库 reload 时注入。配方、模型、语言文件因此能走原版管线，而不是每个模组自己解析一遍。

## 这套设计的代价

- **只对跑通过的组合负责**。字节码改写是逐类、逐方法的，没跑到的路径就是没验证的路径。
- **版本绑定**。偏移（如 `Minecraft` 构造器的 578）和内部方法签名会随版本变，换版本要重新定位。
- **能力系统不完整**。Forge 的 `ICapabilitySerializable`、完整事件 ABI 仍是缺口。
- **性能裁剪会改变原版行为**。暮色森林的 1×1 预加载、落点扫描 16→4 是明确的取舍，不是等价实现。

这些限制写在 [COMPATIBILITY.md](COMPATIBILITY.md) 里，按模组逐项记录。
