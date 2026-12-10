# ModWeft v0.1.16 — 官方 Fabric 依赖修复与 TACZ 进世界崩溃链修复

日期：2026-12-11
基线：v0.1.15（Phase 4 三运行时验收）

## 这次修了什么

### 1. 官方 Fabric 0.20.1 对 `mods-mixed6` 的依赖失败

`mods-mixed6` 里的 merged PAL 在 `fabric.mod.json` 中硬依赖：

- `fabric-resource-loader-v1`
- `fabric-command-api-v2`

这不是 Fabric runtime 的问题，而是原验收集刻意没有放 Fabric API；PAL 的 Fabric 入口实际调用了 `ResourceLoader.get` 与 `ClientCommandRegistrationCallback`，只补元数据也不够。

v0.1.16 新增官方 Fabric 的独立测试集：

```text
versions\26.3-Fabric\fabric-mixed6\mods
  - [文本占位符 API] placeholder-api-3.2.0+26.3.jar
  - PlayerAnimationLibMerged-1.2.10+mc.26.3.jar
  - fabric-api-0.167.0+26.3.jar
```

不把 Fabric API 直接塞进 `mods-mixed6`，因为 meta host 自身已嵌入 Fabric API，重复模块会带来 channel/registry 冲突；meta / Neo 仍使用原 `mods-mixed6`。

实测结果：官方 Fabric 0.20.1 加载 56 个 mod，`fabric-command-api-v2 3.1.3` 与 `fabric-resource-loader-v1 3.1.1` 均在场；完成 `Setting user`、`Reloading ResourceManager`、`OpenAL initialized`、`Sound engine started` 与图集创建。

### 2. TACZ 进入世界后的连锁崩溃

TACZ 主入口恢复后，进入世界仍连续触发 7 类崩溃。v0.1.16 逐个修复：

- `RenderPipelines.WORLD_TEXT_SNIPPET` 缺失：把 `fabric-transitive-access-wideners-v1.classtweaker:417` 的规则加入 `ModLoader.registerKnownAccessWideners()`。
- `EntityRenderState.setData` 缺失：新增 `fabric-rendering-v1` 嵌套模块，并用 ASM 给 `EntityRenderState` 注入 `FabricRenderState` 接口，委托 `Hook.renderState*`。
- `CreativeModeTabs` 合成类 `NoClassDefFoundError`：`MixinBridge` 扫描 `$...$<hex>` 内部类，向 Mixin `generateClass` 取字节，并用同包已加载类作为 `privateLookupIn` 锚点。
- `CreativeModeTab cannot be cast to FabricCreativeModeTabImpl`：新增 checkcast 清除，并同步改写 StackMapTable 的 `Object_variable_info`，避免 `VerifyError`。
- `CreativeModeTabAccessor` / `setRow` / `setColumn`：改为 `Hook` 静态桥反射写字段，绕开内部访问器强转。
- `CreativeModeInventoryScreen.getPage` 强转：对 `CreativeModeInventoryScreen` 与 `FabricCreativeGuiComponents` 的 `getPage` 做同样的桥接。
- `Holder.Reference.value()` 高频反射卡顿：注入改为 `Hook.resolveHolderProbe`，用 `VarHandle` 快读已绑定值；只有未绑定 holder 才走带缓存 `Field` 的 `resolveHolder`。

实测全量 mods 进入世界，日志出现：

```text
[agent] CreativeModeTabs paginate bridged: casts=2/1 frames=4/5 set=2 get=1 row=1 column=1  92015 -> 92778
[agent] creative getPage bridged in 51175 -> 51442
[TaCZ Workbench Sync] 212 table recipes from server; tacz namespace: received 203 (gun=70, attachments=107, ammo=25), decoded 203; 4 workbenches
```

按 E 打开创造物品栏不再崩溃，可正常显示“建筑方块”页面；截图见 `docs/evidence/tacz-v0116-inventory.png`。

### 3. 默认安装目录实际覆盖验证

用发布安装器执行：

```text
ModWeftInstaller.exe --cli --game-dir E:\Minecraft\.minecraft --version 26.3 --mods-dir E:\Minecraft\.minecraft\versions\26.3\mods
```

`E:\Minecraft\.minecraft\mcbridge\install.json` 已写入 `installerVersion=0.1.16`、`installedAt=2026-12-11 07:10:17`；根目录 `mcbridge-agent.jar` 的 SHA256 与发布资产一致。重启后日志出现 `logged in with entity id 48` 与 `[TaCZ Workbench Sync] ... decoded 203`，按 E 打开创造物品栏正常，见 `docs/evidence/tacz-v0116-installed-inventory.png`；本次运行没有新增崩溃报告。

## 证据

- `docs/evidence/tacz-v0116-host.log`（610,394 B，SHA256 `46B59130C5E1837F543E9979D6D00CDDF0D5F507FCD6AA50DF8FE95DE56BB05B`）
- `docs/evidence/tacz-v0116-inventory.png`（430,919 B，SHA256 `4328814F798BF766C3479776728872182B498411A711291E41D74B37C1D17509`）
- `docs/evidence/tacz-v0116-search-missing.png`（404,099 B，SHA256 `6FA40B63FEFE0871B7F9925E6E1DC5AE0599B582A13B21C7D286854736B7BEBF`）
- `docs/evidence/tacz-v0116-installed-inventory.png`（319,416 B，SHA256 `3F7A4703733060079F0AE71AFE04D9184B9F99207E2FB8DA3D7E6A2FED837995`）
- `docs/evidence/fabric-mixed6-title.log`（10,918 B，SHA256 `C56994ABAADBD8F1E357CFE1523E68E117E2C590058374FEA1D31CE8BBA44F09`）
- `docs/evidence/v0116-fixes.txt`（4,694 B，SHA256 `670E7C6E5A855445927A5132A71038BC2E48D39F6D8DA5BE85E39676D323A024`）
- 详细说明：`docs/PHASE4.md`、`docs/META_LOADER.md`、`docs/EVIDENCE.md`

## 发布资产

| 资产 | 字节 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 3,014,656 | `F44A383A677A8EF25A52229829E6F6C2605B5CD3A30D6175C3745DCB630A9C3F` |
| `mcbridge-agent.jar` | 2,964,812 | `5B7BACEF440CFF68C814712DACE534DE9285F38F4BDFE4094444F8F63E80B7B1` |
| `mcbridge-stubs.jar` | 21,977 | `C262ED7A98BA8E6B7AAD36D8E86F829DA4F0426EC50AE49CA627594467BF7DF4` |
| `mcbridge-meta.jar` | 33,778 | `B07D992665E49F61EAAFF45650B60AE44BB1E672D397A37D62F282BA6578B083` |
| `mcbridge-fabric-adapter.jar` | 10,636 | `DF2B1D7510605BBF14EE9B405B82C1F78624E5AAD64B385D903B91533C280CBA` |
| `mcbridge-neoforge-adapter.jar` | 5,976 | `92C9FD458CE0672C41CED1958242AB4DAF76AE128A30A607FE3BB477AE691A19` |
| `phase4probe-1.0.0.jar` | 2,087 | `C440B8C3A38C12706C2D7A26E82FE0095858701A059B6E3190D63E4914CA465A` |

## 仍未完成 / 边界

- TACZ 创造物品栏的“搜索物品”页仍把所有物品格渲染成黑紫缺失纹理（见 `tacz-v0116-search-missing.png`）；`TaczDynamicItemModel` 的物品图标/手持模型渲染尚未走通。建筑方块等原版页面正常。
- TACZ 只验证到“进入世界 + Workbench Sync + 打开创造物品栏”，未验证开火、换弹、枪械 HUD 等完整玩法。
- 官方 Fabric 测试集额外需要 `fabric-api-0.167.0+26.3.jar`；`mods-mixed6` 本身仍不含 Fabric API。
- 本机默认安装目录已实际覆盖为 v0.1.16；`E:\Minecraft\.minecraft\versions\26.3\mcbridge\install.json` 仍是旧的 0.1.13 副本，但启动 JSON 实际指向根目录 `E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar`，根目录 manifest 与 agent 哈希已校验。
- Fabric API / Sodium 在 meta host 下的既有失败不在本次修复范围。
