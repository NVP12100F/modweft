# ModWeft v0.1.17 — TACZ 枪械图标、Tooltip 与第一人称模型

日期：2026-12-11
基线：v0.1.16（TACZ 可进世界、可打开创造物品栏）

## 这次修了什么

### 1. 枪包资源没有进入资源包，图标黑紫

`ResourcePackBridge.copyGunPackAssets` 扫描 `mods.getParent()/tacz/*/assets`，把默认枪包资源复制进临时资源包 `mcbridge_mods`。本次运行日志：

```text
[respack] extracted 4899 assets/ file(s) from 7 jar(s)
[respack] copied 3374 tacz gun-pack asset(s)
[respack] mounted 'mcbridge_mods', sources 4 -> 5
Reloading ResourceManager: vanilla, vanilla, tacz_resources, mcbridge_mods
```

枪械物品图标不再显示黑紫缺失纹理。

### 2. 悬停 TACZ 物品崩溃 `Unknown TooltipComponent`

`ClassFile.injectHeadObjectHook` + `Agent` 对 `ClientTooltipComponent.create(TooltipComponent)` 头部注入。`Hook.createClientTooltip` 先通过 Fabric `ClientTooltipComponentCallback` 取 `ClientGunTooltip`，取不到再走原版 switch，避免未知组件直接抛异常。

```text
[agent] ClientTooltipComponent.create hook  3461 -> 3535
```

AK47、M1014、瞄具悬停均不再崩溃。

### 3. TACZ 客户端资源 listener 未执行，枪模型不渲染

根因不是资源包，而是 host 没有织入 Fabric `SimpleReloadInstanceMixin`，TACZ `ClientAssetsManager` 的 listener 从未 `prepare/apply`，`DisplayManager` 数据为空。

`Hook.reloadTaczAssets()` 反射 `ClientAssetsManager.INSTANCE.listeners`，逐个调用 `prepare` / `apply`。只跳过 `GltfManager` 与 `ClientAssetsManager$` 内部类，保留 `ScriptManager`，否则会缺 state machine 脚本：

```text
[tacz] client assets reload ok=12 skip=2 fail=0 gunDisplay=true
```

### 4. 第一人称持枪渲染 `IllegalAccessError`

- TACZ `IlluminatedMaterials$Translucent` 访问 `RenderPipelines` 的多个 package-private snippet 字段。对 `net/minecraft/client/renderer/RenderPipelines` 调 `ClassFile.makeAllFieldsPublic()`：

```text
[agent] RenderPipelines fields widened 44  36651 -> 36651
```

- TACZ `IlluminatedMaterials.create` 调 `RenderType.create(String, RenderSetup)`，26.3 中是 private。改为 public：

```text
[agent] RenderType.create widened to public  12938 -> 12938
```

修复后 `GunItemRendererWrapper.renderFirstPerson` → `BedrockGunModel.submit` 真正执行，M1014 第一人称枪身、瞄具与手臂可见。

### 5. 子弹实体没有 renderer，开一枪就 NPE

TACZ 子弹实体未注册 `EntityRenderer`，`EntityRenderDispatcher.shouldRender` 对 null renderer 调用 `shouldRender` 崩溃。对 `shouldRender` 注入 missing-renderer guard，renderer 为 null 时直接返回 `false` 并取消本次渲染：

```text
[agent] EntityRenderDispatcher missing-renderer guard  26924 -> 27143
```

带子弹实体的世界可正常进入，不再因开火崩溃。

### 6. `ForgeConfigSpec.ConfigValue.getDefault()` 缺失

TACZ `TuningValues` 调用 `ConfigValue.getDefault()`，host 的 Forge API stub 没有该方法，抛 `NoSuchMethodError`。已补 `getDefault()` 返回当前 `value`。

## 实测结果

最终发布构建（版本水印 `ModWeft v0.1.17`）在 `E:\Minecraft\.minecraft\versions\26.3` 实测：

- 主菜单水印为 `ModWeft v0.1.17`。
- 创造物品栏 TACZ 标签页图标正常，不再黑紫。
- 悬停 M1014 / AK47 / 瞄具 tooltip 正常，不崩溃。
- 第一人称 M1014 枪身、瞄具、手臂完整可见。
- Iris 已加载（`enableShaders=false`），未出现 `no attachment group for hand_cutout`。
- 日志出现 `logged in with entity id 83`，本次运行没有新增崩溃报告。

## 已知限制

- **Iris 光影开启时仍会崩**：TACZ 的 `tacz:pipeline/illuminated_cutout_hand` 被 Iris 匹配为 `HAND_CUTOUT`，但 `WorldRenderTargets` 没有对应 attachment plan，抛 `IllegalArgumentException: no attachment group for hand_cutout`。当前规避方式是 `config/iris.properties` 设 `enableShaders=false`；Iris 本身仍可加载。这是上游 Iris / TACZ pipeline attachment 兼容问题，尚未在 v0.1.17 解决。
- TACZ 部分 tooltip 与暂停菜单仍显示原始翻译键，例如 `tooltip.tacz.gun.*`、`gui.tacz.view_tuning.title`。属于文案本地化问题，不影响功能。

## 证据

| 文件 | 字节 | SHA256 |
|---|---:|---|
| `docs/evidence/tacz-v0117-release-world.png` | 471,362 | `CDA6D77526CF3EDCC0C489015A67407421EA13C1380E4A930AB0FDD4E108DB93` |
| `docs/evidence/tacz-v0117-release-title.png` | 632,009 | `64E519033C744FA53EF4001AC7CB1D0205B058B54055F4C9B7A668F628B2FFD1` |
| `docs/evidence/tacz-v0117-firstperson.png` | 531,814 | `05195E5E33FD6C724AA994DD05F22DF017401E715FF3B71FA674B9E826AF31FE` |
| `docs/evidence/tacz-v0117-inventory.png` | 275,418 | `CFF36D751638A06E84A00B2A237A47C55A5035714F261F97278E3EC1E7BF65F3` |
| `docs/evidence/tacz-v0117-tooltip.png` | 255,705 | `5649D568A2030AD1EE483AFF46B7463F9A3F5E49EE4601E5F778F744FD0EFB37` |
| `docs/evidence/tacz-v0117-icons.png` | 334,502 | `857566172E668F83A82857546EF8F4ED86D6B48F13A6CE11283E6A355169C627` |
| `docs/evidence/tacz-v0117-host.log` | 161,968 | `4249C87BC3BB7E82EE61134F4D707EE21ED7C4C3D626220EFAE66B2E4F3AAA58` |

`tacz-v0117-release-world.png` 与 `tacz-v0117-release-title.png` 来自最终 v0.1.17 发布构建；`tacz-v0117-host.log` 同一次运行。

## 发布资产

| 资产 | 字节 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 3,020,288 | `EAA05D3C4FE50B7AA2269B105FCF936B5EF80C579FF064151BE93F9728D7C026` |
| `mcbridge-agent.jar` | 2,970,137 | `397B9F93D0149E24CD8B1C487620BD662CF0AE2927E997479D93C457B92D21BC` |
| `mcbridge-stubs.jar` | 21,977 | `22ADFEE72A1DFE722B2CAF0ACCA4990346E4B78EB2C0ABBD8548AD3635CD3826` |
| `mcbridge-meta.jar` | 33,778 | `8D89879BCD97B16DE855A1D0BC99B8680EAEA5EF96EB034378632299AAE5BDBB` |
| `mcbridge-fabric-adapter.jar` | 10,636 | `4A8F757143FB3FE06B495FF30F7AA659F380875E06996B26D4B5DF8E6EC0B78B` |
| `mcbridge-neoforge-adapter.jar` | 5,976 | `F86A4D5473B6F75BA9882A93070BECE0955D60E4C3EE11D33F7D2EEA82E8D2A1` |
| `mcbridge-fabric-guest.jar` | 378,512 | `F440D9D4A3D55A65A020152FD0726F06750F5C607AE3EB387333604105701879` |
| `mcbridge-fabric-bootstrap.jar` | 2,493 | `C9544E3C7D192096256471DEE27886ACB593AFE2CE79B12FDF1BCBD69056D28B` |
| `phase4probe-1.0.0.jar` | 2,087 | `D2C321490D522819317BC86275BC2A2C092768713EC5E61D65C7D2C0F9597E2E` |

## 安装

```text
ModWeftInstaller.exe --cli --game-dir E:\Minecraft\.minecraft --version 26.3 --mods-dir E:\Minecraft\.minecraft\versions\26.3\mods
```

安装后 `E:\Minecraft\.minecraft\mcbridge\install.json` 写入 `installerVersion=0.1.17`，`installedAt=2026-12-11 22:37:33`。
