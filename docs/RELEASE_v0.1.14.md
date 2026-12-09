# ModWeft v0.1.14 — meta-loader Phase 4

> 注：v0.1.14 的“官方 NeoForge 运行时不可用”限制已在 v0.1.15 补齐。官方 NeoForge 26.3.0.119 已真实启动并进入同一世界；三运行时 tick/registry probe 也为 `pass=true`。本文件保留为当时的历史记录，最新结论见 `docs/RELEASE_v0.1.15.md` 与 `docs/PHASE4.md`。

## 这版做了什么

- **meta-loader 混合启动**：同一个 `versions\26.3\mods` 目录里，Fabric-only 模组交给 FabricAdapter，双元数据（`fabric.mod.json` + `META-INF/neoforge.mods.toml`）模组交给 NeoForgeAdapter。
- **统一管线**：`fabric-class-tweaker -> neoforge-access-transformer`，两套 Mixin 配置在 Mixin 初始化后统一 flush。
- **DifferentialProbe**：新增 `mcbridge.meta.DifferentialProbe`，扫描 mods 目录、按元数据分类每个 jar、分别跑两个 adapter，断言两边 mod 集合不重叠，并输出 JSON。
- **Phase 4 实测**：`mods-mixed6`（Fabric-only `placeholder-api` + 双元数据 `PlayerAnimationLibMerged`）完成双发现，`Setting user: SuperPlayer`，标题出现，随后进入单人世界。

## 实测结果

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

DifferentialProbe：

```text
jarsTotal=2
mergedJars=1
fabricOnlyJars=1
unclaimedJars=0
fabricActualMods=1
neoforgeActualMods=1
overlappingModIds=[]
pass=true
```

同目录下官方 Fabric Loader 0.20.1 在标题前失败：`PlayerAnimationLibMerged` 的 Fabric 元数据硬依赖 `fabric-resource-loader-v1` 与 `fabric-command-api-v2`，验收集刻意没有放 Fabric API。meta-loader 把 merged jar 交给 FML，因此不走这份 Fabric 依赖。这是预期的路由差异。

## 证据

- 标题：`docs/evidence/meta-phase4-title-v0114.png`（705,199 B，SHA256 `28491A7C5CB1A7D8A2CEB4BC47D2480EC744CF1144701639869202F27795EEA6`）
- 世界：`docs/evidence/meta-phase4-world-v0114.png`（453,653 B，SHA256 `761B789B18AF8DDA24056A4F5D5814658C4F9087EB5ED3DBB20E23146AAD0F25`）
- 启动日志：`docs/evidence/meta-phase4-launch.log`（399,164 B，SHA256 `A823F76AF25BEBB85FC26572A0BBA15773825871464BF914CEDD60A36791CFF1`）
- 差分 JSON：`docs/evidence/meta-phase4-differential.json`（2,595 B，SHA256 `18CA1B019E59919FEB8A7AB7E8E3A4C2932417C8C5EAAAE2044B5858ECC8A947`）
- 官方 Fabric 对照：`docs/evidence/meta-phase4-official-fabric.log`
- 断言：`docs/evidence/meta-phase4-verification.txt`
- 设计与限制：`docs/PHASE4.md`

## 已知限制

- 本机没有官方 NeoForge 客户端运行时；Neo 侧参考是 vendored FML 12.0.17 adapter，不是“官方 NeoForge 客户端”对照。
- 注册表内容与事件触发次数的逐项计数器还没接入；当前差分覆盖加载集合、mixin 配置、AT 规则、世界进入。
- Fabric API + Sodium 在 meta host 下仍有已知失败（`OrderedSubmitNodeCollector` 访问错误、Sodium 客户端入口未初始化），不在本验收集内。
- 默认 host 的 TACZ `Prepared gun pack sync` 回归仍未修复。安装器只按 v0.1.14 打包同一版 agent/stubs，不宣称该回归已解；日常整合包请先留在 v0.1.13。

## 资产

- `ModWeftInstaller.exe` — 3,008,000 B — SHA256 `843946B4A0855CF063A99A6B87EEA3B1B848D98F00F80900C5584FDEE90B9E71`
- `mcbridge-agent.jar` — 2,958,090 B — SHA256 `BAAE2DA6EFFE4B3E488E50C3D79E65271FEAF2D11D55F95FE8C02F976AD2F599`
- `mcbridge-stubs.jar` — 21,977 B — SHA256 `E4A90F134BCF48701EE7E3E07C18BE91624748BFEC30A9E5D6C36501239601BB`
- `mcbridge-meta.jar` — 33,694 B — SHA256 `C86D690251DAAAF3C6D70BBAF030F6A5C71CA0668A9054531D5C76F1D659ACFD`
- `mcbridge-fabric-adapter.jar` — 10,636 B — SHA256 `EDF6A28BC6AF8342858F4951F8951AD566340F8ED3ACADE00DE473355FC9546E`
- `mcbridge-neoforge-adapter.jar` — 5,976 B — SHA256 `6FDA4EC2843DF614ACE2CF95093D448F1606E214872DC362209AAE58CCEF6422`

