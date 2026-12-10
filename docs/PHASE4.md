# Phase 4 — 混合加载与 Differential Probe

日期：2026-12-09（本地）
验收集：`E:\Minecraft\.minecraft\versions\26.3\mods-mixed6`
官方 NeoForge：`E:\Minecraft\.minecraft\versions\26.3-NeoForge_26.3.0.119`（26.3.0.119）
官方 Fabric：`E:\Minecraft\.minecraft\versions\26.3-Fabric`（Loader 0.20.1）

## 1. 验收集

| Jar | 元数据 | 路由 |
|---|---|---|
| `[文本占位符 API] placeholder-api-3.2.0+26.3.jar` | 只有 `fabric.mod.json` | Fabric adapter |
| `PlayerAnimationLibMerged-1.2.10+mc.26.3.jar` | 同时有 `fabric.mod.json` 与 `META-INF/neoforge.mods.toml` | FML adapter（Fabric adapter 的 `filterFabricOnly` 会把它排除） |

这是最小的“同一物理目录里同时存在 Fabric-only 和双元数据模组”的组合。

## 2. Differential Probe

实现：`src/meta/mcbridge/meta/DifferentialProbe.java`

探针做三件事：

1. 扫描 mods 目录，按 `fabric.mod.json` / `neoforge.mods.toml` 给每个 jar 分类：`fabric-only`、`neo-only`、`merged`、`unclaimed`。
2. 在独立 child loader 中分别运行 `FabricAdapter` 与 `NeoForgeAdapter`，收集 mod id、entrypoint 数、mixin 配置、AT 规则、错误。
3. 断言路由不重叠：Fabric 只看到 fabric-only，Neo 只看到 neo-only + merged；并输出 JSON。

复现：

```powershell
.\build.ps1 -SkipDeploy

& 'C:\Users\朱洪毅\AppData\Roaming\.minecraft\runtime\java-runtime-epsilon\bin\java.exe' `
  -cp 'out\jars\mcbridge-meta.jar' `
  '-Dmcbridge.fabric.adapter.jar=out\jars\mcbridge-fabric-adapter.jar' `
  '-Dmcbridge.neoforge.adapter.jar=out\jars\mcbridge-neoforge-adapter.jar' `
  '-Dmcbridge.project.dir=.' `
  mcbridge.meta.DifferentialProbe `
  'E:\Minecraft\.minecraft\versions\26.3' `
  'E:\Minecraft\.minecraft\versions\26.3\mods-mixed6' `
  'E:\Minecraft\.minecraft\versions\26.3\26.3.jar' `
  'docs\evidence\meta-phase4-differential.json'
```

实测结果（`docs/evidence/meta-phase4-differential.json`）：

| 项 | Fabric adapter | NeoForge adapter |
|---|---|---|
| 物理 jar 声明的 mod | 1（`placeholder-api`） | 1（`player_animation_library`） |
| 额外内置 mod | `fabricloader`、`mixinextras`、`java`、`minecraft` | 无 |
| mixin 配置 | 1（`mixinextras.init.mixins.json`） | 1（`player_animation_library.mixins.json`） |
| AT 规则 | — | 1 |
| 错误 | 0 | 0 |

探针断言：

- `jarsTotal=2`、`mergedJars=1`、`fabricOnlyJars=1`、`unclaimedJars=0`
- `claimedByBothJars=0`、`overlappingModIds=[]`
- `fabricActualMods=1` 与 `fabricExpectedActualMods=1` 一致
- `neoforgeActualMods=1` 与 `neoforgeExpectedActualMods=1` 一致
- `pass=true`

## 3. 三路对照

### 3.1 ModWeft meta-loader

`mods-mixed6` 启动日志：

```text
[meta] fabric adapter: mods=3 entrypoints=0 mixin_configs_registered=1 namespace=official
[meta] neoforge adapter: mods=1 modlist=1 mixin_configs=1 mixin_configs_registered=1 at_files=1 errors=0
[meta] pipeline=fabric-class-tweaker -> neoforge-access-transformer
[meta] mixin configs flushed=2
[08:16:34] Setting user: SuperPlayer
[08:16:41] [STDOUT]: [splash] title screen first frame
[08:21:21] Time elapsed: 3365 ms
[08:21:23] SuperPlayer[local:E:7c168bd2] logged in with entity id 42 at (2.5, 69.0, 6.5)
```

进入世界成功，截图 `docs/evidence/meta-phase4-world.png`（429,320 B，SHA256 `2A1A92F40DA090F76E08310989B51F0C5F00B3F7842AD429D29F954C05A8F0D6`）。
标题截图 `docs/evidence/meta-phase4-title.png`（703,760 B，SHA256 `53F556568E59E73EA0F8D55761A90591DD19254B3898C43A4274A478D627FC0D`）。

### 3.2 官方 Fabric Loader 0.20.1

只用 `mods-mixed6` 原目录时，官方 Fabric 会在标题前因为 PAL 的 Fabric 元数据硬依赖而失败：

```text
Immediate reason: [HARD_DEP_NO_CANDIDATE player_animation_library 1.2.10+mc.26.3
  {depends fabric-resource-loader-v1 @ [*]}, ROOT_FORCELOAD_SINGLE ...]
Reason: [HARD_DEP ... {depends fabric-resource-loader-v1 @ [*]},
  HARD_DEP ... {depends fabric-command-api-v2 @ [*]}]
```

这不是 Fabric runtime 的问题，而是验收集刻意没有放 Fabric API；PAL 的 Fabric 入口实际调用了 `ResourceLoader.get` 与 `ClientCommandRegistrationCallback`，所以只补元数据也不够。

v0.1.16 增加了官方 Fabric 的独立测试集 `versions\26.3-Fabric\fabric-mixed6\mods`：原 `mods-mixed6` 两个 jar + `fabric-api-0.167.0+26.3.jar`。不把 Fabric API 直接塞进 `mods-mixed6`，是因为 meta host 自身已嵌入 Fabric API，重复模块会带来 channel/registry 冲突；meta 与 Neo 仍使用原 `mods-mixed6`。

实测日志 `docs/evidence/fabric-mixed6-title.log`（10,918 B，SHA256 `C56994ABAADBD8F1E357CFE1523E68E117E2C590058374FEA1D31CE8BBA44F09`）：

```text
Loading Minecraft 26.3 with Fabric Loader 0.20.1
Loading 56 mods:
  |-- fabric-command-api-v2 3.1.3+fcdff87f5d
  |-- fabric-resource-loader-v1 3.1.1+5af7744b5d
Setting user: SuperPlayer
Backend library: LWJGL version 3.4.3-snapshot
Reloading ResourceManager: ... fabric-command-api-v2 ... fabric-resource-loader-v1 ... player_animation_library
OpenAL initialized ...
Sound engine started
Created: 2048x2048x4 minecraft:textures/atlas/blocks.png-atlas
```

依赖解析、PAL 入口、客户端资源重载、声音与图集初始化均通过；官方 Fabric 不再因缺 `fabric-resource-loader-v1` / `fabric-command-api-v2` 在标题前失败。该测试集与 `mods-mixed6` 的差异被明确记录为“官方 Fabric 额外需要 Fabric API”，不是 meta 路由差异。

### 3.3 官方 NeoForge 26.3.0.119

使用真实官方客户端 profile 启动（`mainClass=net.neoforged.fml.startup.Client`，141 个库，patched jar 41,483,720 B）。启动脚本 `tools/phase4/launch-neoforge.ps1`，日志 `docs/evidence/meta-phase4-neoforge.log`（18,930 B，SHA256 `07FE7CA66653A9D6C470CC28A16356A019D7CFC27637200FFB4D483721E9D325`）。

关键日志：

```text
NeoForge 26.3.0.119 (neoforge)
Player Animation Library 1.2.10+mc.26.3
File mods/[文本占位符 API] placeholder-api-3.2.0+26.3.jar is a Fabric mod and cannot be loaded
Mods loaded with 1 warning(s)
Setting user: SuperPlayer
Time elapsed: 3263 ms
SuperPlayer[local:E:f300ff46] logged in with entity id 74 at (2.5, 69.0, 6.5)
Loaded 1866 advancements
```

标题截图 `docs/evidence/meta-phase4-neoforge-title.png`（534,574 B，SHA256 `0B1AAEABFB4018189CD03D3D2632D999F63FFDA53C12F7180279EF4D6689FF5D`）。
世界截图 `docs/evidence/meta-phase4-neoforge-world.png`（433,875 B，SHA256 `ECED997E666600F9A2BC3B6F6B90F36453A14005E0BE17654739AE5EDF03757D`）。

`placeholder-api` 是 Fabric-only，官方 NeoForge 跳过它是预期差异；官方 Neo 的内容 mod 实际只有 `player_animation_library`，meta 则同时加载 Fabric 的 placeholder 与 Neo 的 PAL。两边进入同一世界 `(2.5, 69.0, 6.5)`，实体 id 60 / 74 是不同会话的正常差异。

## 4. 真正三运行时同表对照（shared tick probe）

为了不再只比较“日志里的 mod 列表”，新增 `phase4probe-1.0.0.jar`：同一个 `@Mixin(Minecraft.class)` 同时写入 `fabric.mod.json` 与 `META-INF/neoforge.mods.toml`（`[[mixins]] config`），三个运行时加载同一段代码，在客户端 tick 20/100 打印注册表大小。

| 运行时 | 加载方式 | tick 20 | tick 100 | items | blocks | entityTypes |
|---|---|---|---|---|---|---|
| 官方 Fabric 0.20.1 | `KnotClient` + `probe-game/mods` | 已触发 | 已触发 | 1658 | 1286 | 161 |
| 官方 NeoForge 26.3.0.119 | `net.neoforged.fml.startup.Client` + `probe-game/mods` | 已触发 | 已触发 | 1658 | 1286 | 161 |
| ModWeft meta | `MetaLaunch.ps1 -Mods mods-phase4probe` | 已触发 | 已触发 | 1658 | 1286 | 161 |

- meta 日志明确有 `[mixin] apply phase4probe.mixins.json:MinecraftTickProbe from mod (unknown) from net.minecraft.client.Minecraft`。
- 三份日志都有 `Setting user: SuperPlayer`，均到达标题并持续 tick。
- 对比脚本 `tools/phase4/compare-probe.ps1` 输出 `docs/evidence/meta-phase4-probe-comparison.json`，`checks.pass=true`，`allThreeRegistryMatch=true`。

这补齐了注册表计数与事件触发两项：事件计数至少覆盖共享 tick handler（tick 20/100），注册表覆盖 items / blocks / entityTypes。它不是“所有注册表逐项 dump”，但已经能证明三个运行时的运行时状态在同一量级且完全相等。

## 5. 差异结论

| 观察 | 解释 | 状态 |
|---|---|---|
| 官方 Fabric 原 `mods-mixed6` 失败 | PAL 的 Fabric 元数据硬依赖 Fabric API；原目录刻意没有 API | 预期；v0.1.16 用独立 `fabric-mixed6` + Fabric API 验证通过 |
| Fabric 只看到 1 个物理 mod | `filterFabricOnly` 排除了含 `neoforge.mods.toml` 的 PAL | 预期 |
| Neo 只看到 PAL | FML 只接管带 Neo 元数据的 jar | 预期 |
| 官方 Neo 跳过 `placeholder-api` | Fabric-only mod 不会被 NeoForge 加载 | 预期 |
| 三运行时 tick/注册表计数 | 1658 items / 1286 blocks / 161 entityTypes 完全一致 | 已验证 |
| 没有重复 mod id | 过滤后两边集合不相交 | 已验证 |

未解释差异：无（`docs/evidence/meta-phase4-comparison.json` 中 `unexplainedDifferences=[]`）。

## 6. 仍未完成

- 事件计数只覆盖共享 client tick mixin，不是每个 mod event bus 回调的逐项计数。
- 注册表对比是 items / blocks / entityTypes + advancement 数，不是完整注册表逐项 dump。
- Fabric API / Sodium 在 meta host 下仍有已知失败（`OrderedSubmitNodeCollector` 访问错误、Sodium 客户端入口未初始化），不在本验收集内。
- TACZ `Prepared gun pack sync` 回归已定位并修复：旧部署的 agent/stubs 落后于 v0.1.15 构建，导致 `Version.parse` / `IConfigSpec.isEmpty` / `ItemModels.ID_MAPPER` 连锁失败；同时修复了 Iris `Options$Anonymous$...` 合成类在 Unsafe 失败后无法走 `privateLookupIn` 回退的问题。全量 mods 已进入世界，出现 `[TaCZ Workbench Sync] 212 table recipes ... decoded 203`，证据见 `docs/evidence/tacz-workbench-sync-host.log`。
- TACZ 进世界后的 7 类连锁崩溃已修复到“可打开创造物品栏”：`WORLD_TEXT_SNIPPET` AW、`EntityRenderState.setData`、`CreativeModeTabs` 内部合成类、`FabricCreativeModeTabImpl` / `CreativeModeTabAccessor` 强转、`getPage` 强转与 `Holder.Reference.value()` 性能回归。最新证据见 `docs/evidence/tacz-v0116-host.log` 与 `docs/evidence/tacz-v0116-inventory.png`。
- TACZ 的“搜索物品”页仍把所有物品格渲染成黑紫缺失纹理，`TaczDynamicItemModel` 图标/手持模型渲染未走通；开火、换弹与枪械 HUD 未验证。这是 v0.1.16 的已知限制，见 `docs/evidence/tacz-v0116-search-missing.png`。
- 本机默认安装目录已用 v0.1.16 安装器 CLI 实际覆盖并重启验证：根目录 `mcbridge/install.json` 记录 `installerVersion=0.1.16`，`logged in with entity id 48`、`[TaCZ Workbench Sync] ... decoded 203`，按 E 打开物品栏正常；证据见 `docs/evidence/tacz-v0116-installed-inventory.png`。版本目录下的 `versions/26.3/mcbridge/install.json` 仍是旧 0.1.13 副本，但实际启动 JSON 指向根目录 agent。

## 7. 证据清单

- `docs/evidence/meta-phase4-title.png`
- `docs/evidence/meta-phase4-world.png`
- `docs/evidence/meta-phase4-launch.log`
- `docs/evidence/meta-phase4-differential.json`
- `docs/evidence/meta-phase4-probe.log`
- `docs/evidence/meta-phase4-official-fabric.log`
- `docs/evidence/meta-phase4-neoforge-title.png`
- `docs/evidence/meta-phase4-neoforge-world.png`
- `docs/evidence/meta-phase4-neoforge.log`
- `docs/evidence/meta-phase4-comparison.json`
- `docs/evidence/meta-phase4-probe-fabric.log`
- `docs/evidence/meta-phase4-probe-neoforge.log`
- `docs/evidence/meta-phase4-probe-meta.log`
- `docs/evidence/meta-phase4-probe-comparison.json`
- `docs/evidence/meta-phase4-verification.txt`
- `docs/evidence/fabric-mixed6-title.log`（v0.1.16 官方 Fabric + Fabric API）
- `docs/evidence/tacz-workbench-sync-host.log`（v0.1.16 全量 mods 进入世界并出现 Workbench Sync）
- `docs/evidence/v0116-fixes.txt`（v0.1.16 两个回归的汇总证据）


