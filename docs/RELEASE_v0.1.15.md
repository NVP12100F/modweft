# ModWeft v0.1.15 — Phase 4 三运行时验收

## 这版做了什么

- **补齐官方 NeoForge 运行时**：使用真实 `26.3-NeoForge_26.3.0.119` 客户端 profile（`mainClass=net.neoforged.fml.startup.Client`）启动，不再只依赖 vendored FML adapter 做 Neo 侧参考。
- **同一世界对照**：官方 NeoForge 与 ModWeft meta 进入同一个 `mods-mixed6` 世界，坐标均为 `(2.5, 69.0, 6.5)`；官方 Neo `entity id 74`，meta `entity id 42`。
- **配置加载修复**：Phase 4 测试 jar 的 Neo 元数据改用 NeoForge 26 的 `[[mixins]] config = ...` 格式；`DifferentialProbe` 同步识别该格式。
- **共享 tick/registry probe**：新增 `phase4probe-1.0.0.jar`，同一个 `@Mixin(Minecraft.class)` 同时写入 Fabric 与 Neo 元数据；官方 Fabric、官方 NeoForge、meta 三个运行时都触发 tick 20/100，注册表快照完全一致。
- **三路对比脚本**：`tools/phase4/compare.ps1`、`compare-probe.ps1` 生成 `meta-phase4-comparison.json` 与 `meta-phase4-probe-comparison.json`，均为 `pass=true`。

## 实测结果

官方 NeoForge 26.3.0.119：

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

共享 probe：

```text
official Fabric:   PHASE4_PROBE tick=20 items=1658 blocks=1286 entityTypes=161
official NeoForge: PHASE4_PROBE tick=20 items=1658 blocks=1286 entityTypes=161
ModWeft meta:      PHASE4_PROBE tick=20 items=1658 blocks=1286 entityTypes=161
```

三个运行时也都打印 `tick=100`，数值相同。meta 日志包含：

```text
[mixin] apply phase4probe.mixins.json:MinecraftTickProbe from mod (unknown) from net.minecraft.client.Minecraft
```

三路对比：

```text
meta.fabricMods=3
meta.neoMods=1
officialNeoforge.contentModIds=player_animation_library
meta.world.entityId=42
officialNeoforge.world.entityId=74
meta.world.position=2.5, 69.0, 6.5
officialNeoforge.world.position=2.5, 69.0, 6.5
meta.maxAdvancements=1866
officialNeoforge.maxAdvancements=1866
checks.pass=True
unexplainedDifferences=[]
```

同目录官方 Fabric 0.20.1 仍在标题前失败，缺少 `fabric-resource-loader-v1` 与 `fabric-command-api-v2`；这是 `PlayerAnimationLibMerged` 的 Fabric 元数据硬依赖，meta 把 merged jar 交给 FML 后不解析这份依赖。该失败是预期差异，不是未解释 bug。

## 证据

- 官方 NeoForge 标题：`docs/evidence/meta-phase4-neoforge-title.png`（534,574 B，SHA256 `0B1AAEABFB4018189CD03D3D2632D999F63FFDA53C12F7180279EF4D6689FF5D`）
- 官方 NeoForge 世界：`docs/evidence/meta-phase4-neoforge-world.png`（433,875 B，SHA256 `ECED997E666600F9A2BC3B6F6B90F36453A14005E0BE17654739AE5EDF03757D`）
- 官方 NeoForge 日志：`docs/evidence/meta-phase4-neoforge.log`（18,930 B，SHA256 `07FE7CA66653A9D6C470CC28A16356A019D7CFC27637200FFB4D483721E9D325`）
- meta 标题：`docs/evidence/meta-phase4-title.png`（703,760 B，SHA256 `53F556568E59E73EA0F8D55761A90591DD19254B3898C43A4274A478D627FC0D`）
- meta 世界：`docs/evidence/meta-phase4-world.png`（429,320 B，SHA256 `2A1A92F40DA090F76E08310989B51F0C5F00B3F7842AD429D29F954C05A8F0D6`）
- 三路对比：`docs/evidence/meta-phase4-comparison.json`
- 共享 probe 三份日志：`docs/evidence/meta-phase4-probe-fabric.log`、`meta-phase4-probe-neoforge.log`、`meta-phase4-probe-meta.log`
- 共享 probe 对比：`docs/evidence/meta-phase4-probe-comparison.json`
- 断言：`docs/evidence/meta-phase4-verification.txt`
- 设计与限制：`docs/PHASE4.md`

## 已知限制

- 事件计数覆盖共享 client tick mixin（tick 20/100），不是每个 mod event bus 回调的逐项计数。
- 注册表对比覆盖 items / blocks / entityTypes 与 advancement 数，不是完整注册表逐项 dump。
- Fabric API + Sodium 在 meta host 下仍有已知失败（`OrderedSubmitNodeCollector` 访问错误、Sodium 客户端入口未初始化），不在本验收集内。
- 默认 host 的 TACZ `Prepared gun pack sync` 回归仍未修复；安装器只按 v0.1.15 打包同一版 agent/stubs，不宣称该回归已解；日常整合包请先留在 v0.1.13。

## 资产

- `ModWeftInstaller.exe` — 3,008,000 B — SHA256 `7DCF0B2138D2A2F609FF731E4901B2730F33C8F1F502187D7A992F877B69E570`
- `mcbridge-agent.jar` — 2,958,174 B — SHA256 `1615418F85729D0D9E27616D85C72F3EA3C6994E33A32587CF7E549E1A83D735`
- `mcbridge-stubs.jar` — 21,977 B — SHA256 `1D93EABA0E246AC9241C34D5DFE3BD49009E5314D21EC4979F296D9083ADCC46`
- `mcbridge-meta.jar` — 33,778 B — SHA256 `9E0D24AA82DA382A55B349F44730F158DE51CE862300AA427D0D43671A12A7C0`
- `mcbridge-fabric-adapter.jar` — 10,636 B — SHA256 `ED6CC04603257EB88105C4DBE1257D6EC6109882B2A2C7FF4CAE7843A41E365C`
- `mcbridge-neoforge-adapter.jar` — 5,976 B — SHA256 `8E208412ADC044FD5FF68927A48E8DC5EC9DC591C03BB006C4ED87499145D4E8`
- `phase4probe-1.0.0.jar` — 2,087 B — SHA256 `6B268258C9DDAACC4F3CF73A18390C90CC330417E87FCED17B481BDE816B4301`

Release 同时附带 4 个证据资产：

- `meta-phase4-comparison.json` — 5,118 B — SHA256 `C27692DC228F1775649B4FBFB4204AB41B3874A802CCD09786A3571DB1B7EFDB`
- `meta-phase4-probe-comparison.json` — 1,718 B — SHA256 `A9DB66B825978DE2258166E267E5DD9D44B23B0755E88326AEB0E357123DAF5B`
- `meta-phase4-verification.txt` — 5,284 B — SHA256 `3173130DE570D2FA1D58D7C34F4451E681B6E70B18B4A6CDC4D32A6B135A3B35`
- `meta-phase4-neoforge.log` — 18,930 B — SHA256 `07FE7CA66653A9D6C470CC28A16356A019D7CFC27637200FFB4D483721E9D325`

下载核验见 `docs/evidence/release-v0115-verify.txt`：11 个资产全部从 GitHub 重新下载，7 个核心产物与上表一致，11 个资产与本地副本逐字节一致。

