# 实测记录

测试环境：Windows，Minecraft 26.3，JDK 26，Agent 140 个类 / Stub 25 个类。

判定标准：**进世界**（不是停在主菜单）+ **客户端截图落盘** + **无崩溃**。每项都是真实启动一次游戏。

## 一、矩阵

### Fabric 10

| Mod | 进入世界 | 截图 | 崩溃 | 备注 |
|---|---|---|---|---|
| Lithium | ✅ | ✅ | 无 | `Issues=12 / partial(689)`：区块锁、tick、实体导航等优化被跳过 |
| FerriteCore | ✅ | ✅ | 无 | 纯 Mixin |
| EntityCulling | ✅ | ✅ | 无 | |
| ImmediatelyFast | ✅ | ✅ | 无 | |
| AppleSkin | ✅ | ✅ | 无 | |
| ModMenu | ✅ | ✅ | 无 | 可选入口缺失被记为 `ClassLoaderErrors`，不影响主链 |
| MouseTweaks | ✅ | ✅ | 无 | |
| Jade | ✅ | ✅ | 无 | |
| VeinMiner | ✅ | ✅ | 无 | |
| Continuity | ✅ | ✅ | 无 | |

结果：**10/10 PASS**，单项约 152 秒。

### Forge 10

Cherished Worlds、FastIPP、ForgeConfigAPIPort、GeckoLib、Iceberg、MouseTweaks、NoChatReports、Spark、TerraBlender、Xaero Minimap：**10/10 PASS**，全部 `Ctor=True`、`World=True`、`Shot=True`。

Forge 的 `@Mod` 构造器注入、`ForgeConfigSpec`、事件总线在这 10 个模组上够用。扩展测试：

| 模组 | 结果 | 备注 |
|---|---|---|
| BetterAdvancements | PASS | |
| CarryOn | PASS（部分） | `Issues=6 / partial(11)`：缺 `ICapabilitySerializable` 等能力接口 |

### NeoForge 10

AppleSkin、Cloth Config、Clumps、Controlling、EntityCulling、FerriteCore、ImmediatelyFast、Lithium、MouseTweaks、NoChatReports：**10/10 PASS**，每项 `Issues=1 / partial(2)`。

### 三加载器混加

同目录同时放 Fabric + Forge + NeoForge 的 9 个 Mod（Lithium、FerriteCore、Continuity、Iceberg、TerraBlender、Cherished Worlds、Clumps、Controlling、Cloth Config），`platform=auto`：**9/9 PASS**，约 182 秒，`Crash=False`。

混合场景里 Lithium 是降级运行：世界能进、能走、能截图，但性能不等同于单独装 Lithium。

### 基线断言

- `verify.ps1`：**106 项通过 / 0 失败**（主菜单、注册表、语言、图标、资源）
- `verify-world.ps1`：**87 项通过 / 0 失败**（进世界、方块状态、配方、实体、截图）

### 客户端渲染模组（PCL 实例实测）

| 模组 | 结果 | 说明 |
|---|---|---|
| Sodium Fabric 0.9.4-beta.2 | ✅ 进世界、渲染、截图 | 需要 `fabric-api`；修复前进世界必崩 `uniformBufferManager is null` |
| Iris Fabric / NeoForge 1.11.7 | ❌ 不可用 | 大面积 mixin 失败；表现为标题文字重叠、右半屏全黑 |

Sodium 之前失败是两个问题叠加：它是**纯客户端模组**（只有 `client` 入口、没有 `main`），而执行顺序只遍历 `ENTRIES`，入口从未跑过；即使跑入口，`fabric-api` 的 `ClientLifecycleEvents.CLIENT_STARTED` 也没有任何代码派发，配置和渲染器仍然不会建立。两处都修好后 Sodium 才真正接管区块渲染。

另外，PCL 或手动启动必须带下面两条 JVM 参数，否则 C2 编译 `mcbridge.agent.Hook::logInjected` 时可能 `EXCEPTION_ACCESS_VIOLATION`：

```
-XX:CompileCommand=quiet
-XX:CompileCommand=exclude,mcbridge/agent/*.*
```

## 二、暮色森林 Re26（4.8.4216）

这是目前打穿过的最重的内容模组：Access Widener、Fabric Attachment、自定义传送门、自定义维度、动态注册表。

| 项 | fresh | 重开同存档 |
|---|---|---|
| 进入世界 | ✅ | ✅ |
| 主世界 → 暮色森林 | ✅ 23 秒 | ✅ 2 秒（缓存命中） |
| 暮色森林 → 主世界 | ✅ 16 秒 | ✅ 18 秒 |
| 连续行走 8 步（每步 4 格，到 x=32） | ✅ 有 2 步瞬时 `loaded=false`，随后恢复 | ✅ |
| 截图 | ✅ | ✅ |
| 崩溃 | 无 | 无 |
| 总耗时 | 322.6 秒 | 202.5 秒 |

### 踩过的三个坑

**1. `Entity.getAttached` 的 `NoSuchMethodError`**

Fabric 的 `AttachmentTargetsMixin` 是"给目标类加方法"的多目标 Mixin。注解注入管线只处理"往已有方法里插代码"，不会合并新增方法。暮色森林的 `TFDataAttachments.getOrCreate` 直接 `invokevirtual Entity.getAttached`，物品实体碰到传送门时客户端崩溃。

修法：在 `Entity` 上补 `AttachmentTarget` 接口与三个转调 `Hook` 的方法，值存在弱引用实体表里。不是完整 attachment 语义（没有 NBT 持久化、同步），但覆盖了 TF 实际用到的三个方法。

**2. `Entity.dimensions` 的 `IllegalAccessError`**

TF 的 access widener 里有 `accessible field ... Entity dimensions`，日志也显示 119 条规则，但 `Entity` 首次加载走的是 attachment 的早退路径，AW 没实际应用；retransform 也会再次被早退挡住。

修法：在早退之前显式 `makeFieldPublic("dimensions", ...)`，并把 `Entity` 加进 retransform 目标。注意 retransform 只能改字段标志、不能新增方法，所以 attachment 的方法桥必须在首次加载时完成。

**3. 首次穿门 2 分 30 秒**

TF 的 `loadSurroundingArea` 会串行加载目标周围 5×5=25 个区块；`findPortalCoords` 再扫 33×33 列。两步叠加，首次建门 150–164 秒。

修法分两步，都保留 TF 自己的落点算法与 fallback：

- `loadSurroundingArea` 整体替换为只加载目标区块（1×1）：首次建门降到 38 秒，目标区块预加载本身只要 5–16 秒；
- `findPortalCoords` 的扫描半径 16→4：首次建门降到 23 秒。

**这是明确的性能裁剪**：极端地形下更早走 fallback，落点可能不如原版讲究。同一座门再次使用会命中 TF 自己的 `TeleporterCache`，2 秒完成——所以"首次建门"和"日常复用"是两个不同的数，不能用后者掩盖前者。

## 三、失败与未打穿的

| 模组 | 现象 | 结论 |
|---|---|---|
| CarryOn | 缺 `ICapabilitySerializable` 等 Forge 能力接口 | 部分可用；补齐能力系统才有戏 |
| InventoryProfilesNext | 缺 Kotlin stdlib | 属于依赖缺失，不是桥接问题 |
| JourneyMap | `JmUILegacy` 覆盖了 26.3 已 final 的 `Screen.init` | 需要按版本重写覆盖点 |
| Collective | 缺 `BlockEvent$PortalSpawnEvent`；补空壳类后 `VerifyError` + 崩溃 | 空壳事件类不是兼容，已回退 |
| BiomesOPlenty / SereneSeasons | 注册表数据解析失败 | 数据包/注册表路径未打通 |
| Sound Physics Remastered | `VerifyError` | 字节码层面不兼容，未定位到具体指令 |

这些不是"再加一个桩"就能解决的。共同点是：它们需要的不是签名，而是**真实语义**（能力系统、事件 ABI、final 方法覆盖规则）。

## 四、怎么复现

```powershell
pwsh -NoProfile -File .\test-known10.ps1
pwsh -NoProfile -File .\test-forge10.ps1 -Loader forge
pwsh -NoProfile -File .\test-forge10.ps1 -Loader neoforge
pwsh -NoProfile -File .\test-mixed3.ps1
pwsh -NoProfile -File .\test-twilight.ps1 -Reload   # 不带 -Reload 会删存档重建
```

每个脚本把结果写到 `results\<场景>\summary.json`，同时保留完整启动日志。矩阵脚本按"日志里的加载行 + 进世界标志 + 截图标志"判定，不看退出码——因为游戏崩溃时进程退出码也可能是 0。

## 五、这些数字的可信度

- **能信的**：进世界、截图、崩溃与否、传送门双向、注册表条目数。这些都有日志行或文件落盘佐证。
- **要打折的**：`Issues / partial` 计数只说明"有多少个注解/桥没应用"，不等于功能等价；Lithium 的 689 条 partial 意味着它大部分优化没跑。
- **没验证的**：长时游玩、多人、区块边界极端地形、其他 MC 版本。当前结论只对 26.3 和上面列出的模组组合负责。
