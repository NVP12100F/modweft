# Meta-loader 架构（同进程混装）

状态：设计已确认，Phase 0 / 0.5 已通过。  
目标版本：ModWeft 0.2 系列。  
最后更新：2026-12-09。

## 1. 产品目标

同一个 Minecraft 进程里同时跑 Fabric 模组与 NeoForge 模组，是 ModWeft 的核心卖点。  
实现方式不是让 Fabric Loader 或 NeoForge FML 中的任何一个当宿主，而是：

```text
ModWeft neutral host
  ├─ GameClassLoader            只加载一次 Minecraft 和共享库
  ├─ TransformerPipeline        AW/AT → Fabric patch → NeoForge patch → compat → Mixin
  ├─ UnifiedMixinService        全 JVM 唯一 Mixin 运行时
  ├─ FabricAdapter              复用 Fabric Loader 的发现/解析/入口，不启动 Knot
  └─ NeoForgeAdapter            复用 FML 的 ModList/事件总线，不启动第二套 FML Mixin
```

Fabric Loader 和 NeoForge FML 都降级为 **adapter**，不再各自抢 `main`、各自建 Mixin、各自建全局单例。

## 2. 明确不做什么

- 不在同一个 JVM 里直接同时启动 `KnotClient` 和 `net.neoforged.fml.startup.Client`。
- 不让两个官方 Loader 各自初始化 `MixinBootstrap`。
- 不用“补更多 stub 到行为等价”替代真实 Loader；stub 只用于链接，语义必须来自 adapter 或真实 Minecraft 调用。
- 不把 meta-loader 当成一次兼容补丁；这是长期维护 Fabric Loader fork 与 FML fork 的工程。

## 3. 五个硬约束

### 3.1 Mixin 只能有一套

Fabric 的 `FabricMixinBootstrap.init()` 硬编码：

- `MixinServiceKnotBootstrap`
- `MixinServiceKnot`

FML 也有自己的 `FMLMixinServiceBootstrap`。两者都会调用全局 `MixinBootstrap.init()`，而 Mixin 的 `MixinEnvironment`、`Transformer`、`Service` 都是进程级单例。

结论：meta-loader 必须自己持有唯一 `UnifiedMixinService`。FabricAdapter / NeoForgeAdapter 只能把各自的 mixin 配置、class provider、refmap 注册进来，不能各自 bootstrap 一套。

### 3.2 全局单例

以下 API 都是进程级静态状态：

- `FabricLauncherBase.setLauncher()`：重复调用抛 `Duplicate setLauncher call!`
- `FabricLoaderImpl.INSTANCE`
- `FMLLoader` 的静态 `loadingModList` / `gameLayer` / `mixinManager`

meta-loader 必须保证每个 adapter 只初始化一次，并且初始化顺序固定。重启/热重载不能靠再调用一次这些 API。

### 3.3 类加载模型不同

- Fabric `KnotClassLoader` 是 package-private final，基于 classpath，不能直接复用为 meta-loader 的游戏 loader。
- NeoForge 26.3 使用 JPMS `ModuleClassLoader`，FML 把游戏和模组分成 module layer。
- 两者都假设自己拥有“加载游戏类”的权力。

meta-loader 的 `GameClassLoader` 必须是唯一加载 Minecraft 的 loader。FabricAdapter 用自定义 `FabricLauncher` 把 `getTargetClassLoader()` 委托给 `GameClassLoader`；NeoForgeAdapter 用自定义 `LaunchContext` 替换 `ModuleClassLoader` 的游戏加载职责，只保留 FML 的模组发现/事件/注册表服务。

### 3.4 Transformer 会改同一个入口类

Fabric 和 NeoForge 都会 patch 原版入口类、注册表、客户端初始化点。两个 patch 直接叠加会冲突。  
`TransformerPipeline` 必须按固定顺序执行，并且每个 patch 都要声明自己的目标和不变量：

```text
Access Widener / Access Transformer
  → Fabric patch
  → NeoForge patch
  → ModWeft compat patch
  → Mixin
```

顺序不能随加载顺序变化；同一目标类被多个 patch 命中时，后者必须能看到前者产物，不能各自从原始字节重写。

### 3.5 依赖版本冲突

Fabric 与 NeoForge 对以下库的版本要求不同：

- ASM
- Gson
- NightConfig
- Mixin
- JarJar

meta-loader 需要 parent-first / child-first 混合策略：

- Minecraft、JDK、共享 API：parent-first，只加载一份。
- Fabric Loader 及其依赖：FabricAdapter 的 child loader，隔离。
- FML 及其依赖：NeoForgeAdapter 的 child loader，隔离。
- 两边都需要的 ASM/Mixin：由 meta-loader 提供唯一版本，adapter 通过受控导出使用，不能再各自 shaded 一份。

## 4. Phase 0 已证明什么

Phase 0 解决的是“agent 能不能在 Fabric Loader 启动时存在”。

结论：**能，但完整 agent 不能作为 Fabric 的 `-javaagent`。**

原因链：

1. JVM 会把 `-javaagent` 的 jar 追加到 system classpath。
2. Fabric 的 `Knot.<clinit>` 调用 `LoaderUtil.verifyClasspath`。
3. 完整 `mcbridge-agent.jar` 里有 shaded `org/objectweb/asm/ClassReader.class`。
4. Fabric 自己的 `asm-9.10.1.jar` 也在 classpath，于是 duplicate ASM，启动直接失败。
5. `Agent.premain` 检测到 `KnotClient` 后提前 return，只能阻止 ModWeft 继续注入，**不能把 agent jar 从 classpath 移除**。

解决方案：

- 新增 `mcbridge-fabric-bootstrap.jar`，只有 `mcbridge/fabricbootstrap/FabricBootstrapAgent.class` + `Premain-Class`。
- 不含 ASM、Mixin、Fabric stub。
- Fabric 配置使用这个最小 agent。
- guest transformer / FabricAdapter 放到独立 jar + 独立 classloader，等 Fabric 启动后再挂入。

实测：Fabric Loader 0.20.1 + 66 模组 + 最小 bootstrap agent，标题界面和单人世界均正常，无 duplicate ASM。证据见 `docs/EVIDENCE.md` 的“Fabric Phase 0”章节。

### 4.1 Phase 0.5：guest transformer 隔离

Phase 0 只证明 agent 存在；Phase 0.5 进一步证明 **guest transformer 可以挂入，且不污染 Fabric classpath**。

结构：

```text
mcbridge-fabric-bootstrap.jar   2,493 B   仅 FabricBootstrapAgent，无 ASM/Mixin/stub
mcbridge-fabric-guest.jar     378,512 B   FabricGuestTransformer + org/objectweb/asm/*
```

bootstrap 用 `URLClassLoader(parent=platform)` 加载 guest jar，再 `Instrumentation.addTransformer`。guest 的 ASM 在 child loader 中，Fabric 的 system classpath 看不到它。

实测：

- guest transformer 收到 `net/minecraft/client/main/Main`、`net/minecraft/SharedConstants` 等类，`loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader`。
- `Loading 66 mods:`，进入单人世界，`logged in with entity id 60`。
- 没有 duplicate ASM，没有 `LoaderUtil.verifyClasspath`。

结论：FabricAdapter 可以直接复用这个挂载点；Phase 1 只需要把只读探针替换成真正的 Fabric patch / AW / mixin 配置注册。

## 5. Phase 1：FabricAdapter

目标：让 Fabric 模组的发现、解析、入口、Mixin 配置由真实 Fabric Loader 代码处理，但游戏加载和 Mixin 由 meta-loader 持有。

计划复用：

- `FabricLoaderImpl` 的 `load()` / `freeze()` / `prepareModInit()`
- `ModDiscoverer`
- `ModResolver`
- `EntrypointStorage`
- `ClassTweaker`（Access Widener）

关键改造：

1. 自定义 `FabricLauncher` 实现，`getTargetClassLoader()` 返回 `GameClassLoader`，不创建 `KnotClassLoader`。
2. `FabricLauncherBase.setLauncher()` 只在 meta-loader 初始化时调用一次。
3. 不调用 `FabricMixinBootstrap.init()`；把 Fabric 的 mixin 配置转交给 `UnifiedMixinService`。
4. `FabricLoaderImpl.INSTANCE` 只创建一次；FabricAdapter 的生命周期由 meta-loader 管理。
5. Fabric 模组的 `fabric.mod.json` 依赖解析仍走 Fabric 的 `ModResolver`，不自己重写版本约束。

Phase 1 的验收：

- Fabric 模组能被 `FabricLoaderImpl` 发现并解析。
- 入口类由 `EntrypointStorage` 调用，且类由 `GameClassLoader` 加载。
- 至少一个 Fabric Mixin 模组通过 `UnifiedMixinService` 注入成功。
- 不启动 Knot，不出现第二套 Mixin。

## 6. Phase 2：NeoForgeAdapter

目标：复用 FML 的 ModList、ModLoader、事件总线，不启动第二套 FML Mixin。

关键点：

- NeoForge 26.3 的 `version.json` mainClass 是 `net.neoforged.fml.startup.Client`，loader 12.0.17，使用 `ModuleClassLoader` / JPMS。
- 自定义 `LaunchContext`，把游戏类加载委托给 `GameClassLoader`。
- FML 的 `ModList` / `ModLoader` 负责 NeoForge 模组发现与生命周期。
- 事件总线保留 FML 实现；Capability、Access Transformer、注册表/数据包路径按 FML 真实实现接入，不再用空壳 stub。
- 不调用 `FMLMixinServiceBootstrap`；NeoForge mixin 配置转交 `UnifiedMixinService`。

Phase 2 的验收：

- 官方 NeoForge 26.3.0.119 的 loader jar 能被 adapter 复用。
- 至少一个 NeoForge 模组通过 FML ModList 加载，事件监听器被调用。
- 不启动第二套 FML Mixin，不与 FabricAdapter 争 `GameClassLoader`。

## 7. Phase 3：统一 Mixin / Transformer

- `UnifiedMixinService` 全 JVM 唯一。
- `TransformerPipeline` 固定顺序：AW/AT → Fabric patch → NeoForge patch → compat → Mixin。
- 每个 patch 声明目标类、优先级、是否可重入。
- Fabric/NeoForge 的 Access Widener / Access Transformer 在同一个 pipeline 里应用，冲突时显式报错而不是静默覆盖。

验收：

- 一个 Fabric 模组 + 一个 NeoForge 模组同时进入同一个世界。
- 两边 Mixin 都生效，且没有重复注入。
- 崩溃报告能区分是哪个 adapter 的 patch 失败。

## 8. Phase 4：Differential probe

对同一个模组组合，分别跑：

1. 官方 Fabric Loader
2. 官方 NeoForge
3. ModWeft meta-loader

比较：

- 加载的模组集合与顺序
- 注册表内容
- 事件触发次数
- Mixin 应用记录
- 世界进入后的关键日志

差异必须可解释；不能解释的差异就是兼容性 bug。

2026-12-09 实测：

- 官方 Fabric 0.20.1、官方 NeoForge 26.3.0.119、ModWeft meta 三条路线都已真实启动并到达标题。
- meta 与官方 NeoForge 使用同一个 `mods-mixed6` 进入同一世界 `(2.5, 69.0, 6.5)`；官方 Neo 因 `placeholder-api` 是 Fabric-only 而给出 1 条预期 warning，meta 则同时加载 Fabric 的 placeholder 与 Neo 的 PAL。
- 原 `mods-mixed6` 在官方 Fabric 上仍会因为缺 `fabric-resource-loader-v1` 与 `fabric-command-api-v2` 在 mod resolution 阶段失败；这是 merged jar 的 Fabric 元数据硬依赖，不是隐藏差异。
- v0.1.16 新增官方 Fabric 的独立测试集 `fabric-mixed6`（原两个 jar + `fabric-api-0.167.0+26.3.jar`），同一 PAL 已通过依赖解析、PAL 入口、客户端资源重载、OpenAL 与图集初始化；日志见 `docs/evidence/fabric-mixed6-title.log`。不把 Fabric API 直接放进 `mods-mixed6`，避免 meta host 重复加载 Fabric API 模块。
- 新增 `phase4probe-1.0.0.jar`（同一个 `@Mixin(Minecraft.class)` 同时写 Fabric/Neo 元数据），三个运行时都触发 tick 20/100，注册表快照完全一致：`items=1658`、`blocks=1286`、`entityTypes=161`。
- `docs/evidence/meta-phase4-comparison.json` 的 `checks.pass=true`、`unexplainedDifferences=[]`；`docs/evidence/meta-phase4-probe-comparison.json` 的 `allThreeRegistryMatch=true`。

## 9. 维护模型

这不是“一次兼容补丁”，而是长期维护两个 Loader fork：

- Fabric Loader fork：跟踪 `FabricLoaderImpl`、`FabricLauncher`、`ModDiscoverer`、`EntrypointStorage` 的上游变化。
- FML fork：跟踪 `FMLLoader`、`ModList`、`ModuleClassLoader`、`LaunchContext` 的上游变化。
- 每个上游版本升级都要重新跑 Phase 1/2/3 的验收矩阵。
- 所有 adapter 改动都要有对应的官方 Loader 行为对照，不能只以“能启动”为标准。

## 10. 当前状态

| 阶段 | 状态 | 说明 |
|---|---|---|
| Phase 0 | 通过 | 最小 bootstrap agent 与 Fabric Loader 共存，66 模组进世界 |
| Phase 0.5 | 通过 | guest transformer 从独立 classloader 挂入，自己的 ASM 不污染 Fabric classpath |
| Phase 1 | 通过 | FabricAdapter 接管 Fabric 发现，入口类由 GameClassLoader 加载，AW 目标过滤生效 |
| Phase 2 | 通过 | NeoForgeAdapter 接管 FML 元数据 / ModList / Mixin 配置 / AT |
| Phase 3 | 通过 | UnifiedMixinService + TransformerPipeline，Fabric AW → NeoForge AT 顺序执行 |
| Phase 4 | 通过 | 官方 Fabric / 官方 NeoForge 26.3.0.119 / meta 三路实测；`mods-mixed6` 双发现并进入世界；共享 tick probe 在三个运行时得到相同注册表计数；官方 Fabric 使用独立 `fabric-mixed6` + Fabric API 通过依赖解析与客户端资源重载 |

Phase 4 的实测细节、差分表和限制见 `docs/PHASE4.md`。当前结论：meta host 能把 Fabric-only 与 merged 模组拆到两个 adapter，混合进入世界；官方 Fabric / 官方 NeoForge / meta 已经能做成同表对比。官方 Fabric 对原 `mods-mixed6` 的依赖失败不是 runtime 坏，而是该目录刻意没有 Fabric API；v0.1.16 用独立测试集补上 API 后已通过。TACZ 全量 mods 的 Workbench Sync 回归也已恢复，进世界后的创造物品栏强转、合成类与 Holder 性能回归也已修到可打开物品栏；证据见 `docs/evidence/tacz-v0116-host.log` 与 `docs/evidence/tacz-v0116-inventory.png`。保留的限制是事件计数只覆盖共享 tick handler、注册表对比不是完整逐项 dump，以及 TACZ 搜索页物品图标仍缺纹理。

现有 ModWeft host（原版 / NeoForge 方向）仍使用 `mcbridge-agent.jar` + stub + 自研转换器；meta-loader 是新增路线，不会直接替换现有 host，直到 Phase 3 验收通过。
