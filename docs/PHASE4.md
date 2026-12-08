# Phase 4 — 混合加载与 Differential Probe

日期：2026-12-09（本地）
验收集：`E:\Minecraft\.minecraft\versions\26.3\mods-mixed6`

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

同一目录启动，日志：

```text
[meta] fabric adapter: mods=3 entrypoints=0 mixin_configs_registered=1 namespace=official
[meta] neoforge adapter: mods=1 modlist=1 mixin_configs=1 mixin_configs_registered=1 at_files=1 errors=0
[meta] pipeline=fabric-class-tweaker -> neoforge-access-transformer
[meta] mixin configs flushed=2
[01:11:04] Setting user: SuperPlayer
[01:11:11] [STDOUT]: [splash] title screen first frame
[01:12:07] Time elapsed: 2561 ms
[01:12:08] SuperPlayer[local:E:6a0b5be1] logged in with entity id 60 at (2.5, 69.0, 6.5)
```

进入世界成功，截图 `docs/evidence/meta-phase4-world.png`（453,653 B，SHA256 `761B789B18AF8DDA24056A4F5D5814658C4F9087EB5ED3DBB20E23146AAD0F25`）。
标题截图 `docs/evidence/meta-phase4-title.png`（705,199 B，SHA256 `28491A7C5CB1A7D8A2CEB4BC47D2480EC744CF1144701639869202F27795EEA6`）。

### 3.2 官方 Fabric Loader 0.20.1

用 `fabric-poc/launch-fabric.ps1 -ModsDir ...\mods-mixed6` 启动同一目录。结果是在标题之前 mod resolution 失败：

```text
Immediate reason: [HARD_DEP_NO_CANDIDATE player_animation_library 1.2.10+mc.26.3
  {depends fabric-resource-loader-v1 @ [*]}, ROOT_FORCELOAD_SINGLE ...]
Reason: [HARD_DEP ... {depends fabric-resource-loader-v1 @ [*]},
  HARD_DEP ... {depends fabric-command-api-v2 @ [*]}]
```

原因可解释：`PlayerAnimationLibMerged` 的 Fabric 侧元数据声明了两个 Fabric API 模块依赖，而该验收集刻意没有放 Fabric API。meta-loader 把 merged jar 交给 FML，Fabric 侧不再解析这份 Fabric 依赖，所以能继续启动。这正是 `filterFabricOnly` 的预期行为，不是隐藏差异。

### 3.3 官方 NeoForge 运行时

当前机器没有 NeoForge 版本目录，也没有 `net.neoforged` 的客户端启动库；因此无法在本机做“官方 NeoForge 客户端”对照。Phase 4 里的 Neo 侧参考是 vendored FML 12.0.17 的 `NeoForgeAdapter` 元数据/AT/Mixin 管线，不能伪称是官方 NeoForge 运行时结果。

## 4. 差异结论

| 观察 | 解释 | 状态 |
|---|---|---|
| 官方 Fabric 失败，meta 成功 | PAL 的 Fabric 元数据依赖 Fabric API；meta 将 merged jar 路由给 FML | 预期 |
| Fabric 只看到 1 个物理 mod | `filterFabricOnly` 排除了含 `neoforge.mods.toml` 的 PAL | 预期 |
| Neo 只看到 PAL | FML 只接管带 Neo 元数据的 jar | 预期 |
| 两侧 mixin 各 1 个 | Fabric 侧 `mixinextras`，Neo 侧 PAL | 预期 |
| 没有重复 mod id | 过滤后两边集合不相交 | 已验证 |

未解释差异：无（在“官方 NeoForge 运行时不可用”的范围内）。

## 5. 仍未完成

- 注册表内容 / 事件触发次数的逐项计数器尚未接入；当前差分覆盖“加载集合、mixin 配置、AT 规则、世界进入”。
- 官方 NeoForge 客户端运行时未安装，因此没有真正的三运行时同表对比。
- Fabric API / Sodium 在 meta host 下仍有已知失败（`OrderedSubmitNodeCollector` 访问错误、Sodium 客户端入口未初始化），不在本验收集内。
- 本阶段是实验性 meta 路线，默认安装器仍是 v0.1.13。

## 6. 证据清单

- `docs/evidence/meta-phase4-title.png`
- `docs/evidence/meta-phase4-world.png`
- `docs/evidence/meta-phase4-launch.log`
- `docs/evidence/meta-phase4-differential.json`
- `docs/evidence/meta-phase4-probe.log`
- `docs/evidence/meta-phase4-official-fabric.log`
- `docs/evidence/meta-phase4-verification.txt`
