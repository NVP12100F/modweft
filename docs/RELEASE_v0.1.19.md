# ModWeft v0.1.19 — TACZ + Iris 光影：修复 hand_cutout

日期：2026-12-12
基线：v0.1.18（真实 Fabric preLaunch / main / client 生命周期）
版本：`0.1.19`

## 这次修了什么

v0.1.18 仍有一个硬限制：Iris 开启光影后，TACZ 的 `tacz:pipeline/illuminated_cutout_hand` 会被 Iris 匹配成 `HAND_CUTOUT`，随后在 `WorldRenderTargets.getAttachmentPlan` 里找不到 `hand_cutout` 的 attachment plan，抛：

```text
java.lang.IllegalArgumentException: no attachment group for hand_cutout
```

v0.1.19 不再要求 `enableShaders=false`。修复分两层：

### 1. 给 ColorAttachmentPlan.Builder 补 hand_cutout 别名

Iris 的 `ColorAttachmentPlan.Builder.requests` 是 `program 名 -> attachment targets` 的映射。Complementary 的 builder 只登记了 `hand` / `hand_translucent`，没有 `hand_cutout`。

`Hook.irisAliasBuilder` 在 `buildGroups(int)` 和 `build(int)` 执行前，把 `hand_cutout` 作为 `hand`（没有则 `hand_translucent`）的别名写进 `requests`。这样构建出的 plan 同时包含：

- `hand` / `hand_translucent` 原条目；
- `hand_cutout`，复用同一组 targets。

`WorldRenderTargets.getAttachmentPlan(Phase, "hand_cutout")` 与 `ColorAttachmentPlan.program("hand_cutout")` 都能直接命中，不再走 `orElseThrow`。

### 2. 给 HAND_CUTOUT 补 TRANSLUCENT 渲染阶段

只补 plan 还不够。TACZ 的 cutout 枪在第一人称 `HandRenderer.renderTranslucent` 里也会被提交，而 Iris 原生 `ShaderKey.HAND_CUTOUT` 的 `getRenderPhases()` 只返回 `OPAQUE`。`ExtendedShader` 因此没有 `TRANSLUCENT` variant，继续报：

```text
java.lang.NullPointerException: world shader used in wrong phase
```

`Hook.irisRenderPhases` 在 `ShaderKey.getRenderPhases()` 头部对 `HAND_CUTOUT*` 返回 `[OPAQUE, TRANSLUCENT]`，让 `ExtendedShader` 同时构建两个 variant，手部半透明 pass 能取到正确的 variant。

### 3. 保留原有 TACZ HandRenderer guard

`Agent` 里原有的 `net/irisshaders/iris/pathways/HandRenderer.isActive` guard 保留，用于避免 TACZ 把未准备好的手部管线交给 Iris；本次修复不依赖关闭光影，也不依赖关闭 guard。

## 实测结果

环境：`E:\Minecraft\.minecraft\versions\26.3`，Fabric，26.3，Iris `1.12.3+mc26.3`，TACZ `1.2.0-fabric.26.3.R1-hotfix`，64 个 Fabric mod。

光影配置：

```properties
enableShaders=true
shaderPack=ComplementaryReimagined_r5.10.1
```

同一次 v0.1.19 运行的关键日志：

```text
[21:18:14] Using shaderpack: ComplementaryReimagined_r5.10.1
[21:18:15] [agent] Iris hand_cutout render phases  18171 -> 18283
[21:18:35] [agent] Iris hand_cutout plan alias  6381 -> 6527
[21:18:41] [hook] iris render phases HAND_CUTOUT += TRANSLUCENT
[21:18:48] Found perfect program match for tacz:pipeline/illuminated_cutout_hand: HAND_CUTOUT
[21:18:49] [TACZ Scope] Pipeline prewarm: all 17 custom pipelines compiled.
[21:20:52] [hook] ModWeft watermark added: 已修改 / ModWeft v0.1.19
```

结果：

- 开启光影后正常进入世界，没有 `no attachment group for hand_cutout`。
- 第一人称持 M1014 正常渲染，TACZ HUD、弹药计数、物品栏均正常；截图见证据。
- 没有 `world shader used in wrong phase`，没有新增 crash report。
- 主菜单右下角水印为 `已修改 / ModWeft v0.1.19`。
- 不再需要把 `enableShaders` 改成 `false`。

## 已知限制

- **ModMenu 仍报 TACZ 的 `ModMenuApi` 实现损坏**：TACZ 在没装 `cloth-config` 时 `getModConfigScreenFactory()` 返回 `null`，ModMenu 21 把 null 放进 `ConcurrentHashMap` 抛 NPE。属于 TACZ 适配 bug，不影响游戏。
- **TACZ 部分音效仍缺失**：默认枪包 `m1014.animation.json` 引用 `tacz:m1014/cloth_move_3`，但 jar 内只有 `cloth_move_1.ogg` / `cloth_move_4.ogg`。属于枪包资源不完整，不影响枪械与 HUD。
- 本次只实测 Complementary Reimagined r5.10.1；其他 shaderpack 的 attachment plan 布局可能不同，但别名逻辑对 `hand` / `hand_translucent` 缺失的情况会安全跳过。

## 证据

同一次 v0.1.19 运行：

| 文件 | 字节 | SHA256 |
|---|---:|---|
| `docs/evidence/iris-v0119-world.png` | 540,913 | `239E68DC30ADEF614A90BDE3E12EC86CFBA281F374FF5D04F2F14A2A86E9A152` |
| `docs/evidence/iris-v0119-title.png` | 487,176 | `0CCF057F319C69379167E2B40365E7DFC6772448F6F4DD8BA32522E237A579CA` |
| `docs/evidence/iris-v0119-host.log` | 222,030 | `B88D63F0283B4E956A6060C0D5293BDB1CCE469F8108D18247D1C77564D52D0A` |

`iris-v0119-world.png` 为开启 Complementary 后的第一人称 M1014、TACZ HUD 与物品栏；`iris-v0119-title.png` 为主菜单 `ModWeft v0.1.19` 水印；日志包含 shaderpack 加载、plan alias、render phase alias 和 pipeline prewarm。

## 发布资产

| 资产 | 字节 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 3,026,432 | `1A4D4BB0B32D614AE3654B3AC4CB451E19956B7D67EAE8B9966371D7194F3E9E` |
| `mcbridge-agent.jar` | 2,976,775 | `CADE116477ADD0E05CCE9B62A06CD2E7D4BC1ED4C4277F3734BAF86BF5C8E81E` |
| `mcbridge-agent-meta.jar` | 2,912,554 | `3C15F39A4075FDCEB4807B27E4B3FD5F146C8369DD4B1476827A6315D8C74181` |
| `mcbridge-stubs.jar` | 21,977 | `42309263B3678EF6B9EE65A2529D55B5941BB32AC7E71FEA797FBACE9CBF3709` |
| `mcbridge-meta.jar` | 33,945 | `E926E865E079D22329B91BE4804579252157901BE7B7760ED283F70DFA1E9619` |
| `mcbridge-fabric-adapter.jar` | 11,128 | `B1167AF179BAFC017FFE8D7176C59498B61A8632BAAA525A6A62FE6B806A1624` |
| `mcbridge-neoforge-adapter.jar` | 5,976 | `4225FFA45AED22E9C78AD2752B650079C625AA1E2D1AD9F6B890552E194AA3A2` |
| `mcbridge-fabric-guest.jar` | 378,512 | `32D838F9377C1447DE3232D2F2FCFE0C92C42ECF23A0F1D0BEA30A6765907E7F` |
| `mcbridge-fabric-bootstrap.jar` | 2,493 | `4FC5CF85F2C2B259F17724CB689D41268FB68264631BD7F5210FA360711155E7` |
| `phase4probe-1.0.0.jar` | 2,087 | `87B9E365F8F97D557B7A04664F1AB7D30451313518D9AFD7FCDEAFB12E8F39D1` |

`iris-v0119-world.png`、`iris-v0119-title.png`、`iris-v0119-host.log` 也作为 Release 资产上传，哈希见上方“证据”表。

## 安装

```text
ModWeftInstaller.exe --cli --install --game-dir E:\Minecraft\.minecraft --version 26.3 --mods-dir E:\Minecraft\.minecraft\versions\26.3\mods
```

meta 模式启动参数：

```text
-Dmcbridge.meta=true
-Dmcbridge.meta.skip.minecraft.inject=true
-Dmcbridge.fabric.adapter.jar=<versionDir>\mcbridge\mcbridge-fabric-adapter.jar
-Dmcbridge.neoforge.adapter.jar=<versionDir>\mcbridge\mcbridge-neoforge-adapter.jar
-Dmcbridge.project.dir=<repo>
```

`-javaagent` 指向 `mcbridge-agent-meta.jar`。
