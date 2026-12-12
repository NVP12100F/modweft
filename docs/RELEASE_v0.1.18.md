# ModWeft v0.1.18 — 真实 Fabric 生命周期：preLaunch / main / client

日期：2026-12-12
基线：v0.1.17（TACZ 图标、Tooltip、第一人称模型可用）
提交：`5667c9b587a11e4fa43338d895d334c86c4c5d10`

## 这次修了什么

v0.1.17 的 Fabric 支持仍然依赖 `ModLoader.scan` 的自定义入口解析，TACZ 能进世界是靠 agent 侧补丁维持局部可用。v0.1.18 把 Fabric 的启动职责交回真实 `FabricAdapter`：由 Fabric Loader 自己发现 mod、执行 `preLaunch`、`main`、`client` 入口，ModWeft 只负责在正确的游戏生命周期位置触发它们。

### 1. FabricAdapter 补上三个入口调用

`FabricBridge` / `FabricAdapter` / `FabricAdapterImpl` 新增：

- `invokePreLaunchEntrypoints()`：调用 `PreLaunchEntrypoint.onPreLaunch()`。
- `invokeMainEntrypoints()`：`prepareModInit(gameDir, null)` 后调用 `ModInitializer.onInitialize()`。
- `invokeClientEntrypoints(Object gameInstance)`：`prepareModInit(gameDir, gameInstance)` 后调用 `ClientModInitializer.onInitializeClient()`。

之前只做了 `load()/loadClassTweakers()/freeze()/prepareModInit()`，生产路径根本没人调用入口点，所以“Fabric 已发现 64 个 mod”并不等于“Fabric 模组已初始化”。

### 2. `main` 入口改到 `BuiltInRegistries.freeze()` 之前

`main` 最早放在 `Main.main` 头，`BuiltInRegistries` 还没 bootstrap；改到 `BuiltInRegistries.validate` 头，TACZ 又报：

```text
Registry is already frozen (trying to add key ResourceKey[minecraft:trigger_type / tacz:target_hit])
```

最终在 `BuiltInRegistries.freeze()V` 头部注入 `Hook.metaMain`。此时原版注册内容已建好、注册表尚未冻结，TACZ 可以注册 `tacz:target_hit`，Fabric API 的 `main` 入口也能正常注册。

### 3. `client` 入口改到 `Minecraft.<init>` 的安全回调点

直接把 `Hook.metaClientConstructed` 插进构造器会破坏操作数栈或 StackMap：

```text
VerifyError: Bad type on operand stack ... invokeinterface
VerifyError: Inconsistent stackmap frames at branch target
```

`MainTransformer` 之后还会对 `Minecraft` 做 `ClassFile.injectAtOffsets`，把常量池条目改成 `"Graphics Backend"`，导致 `getfield` 指向错误。最终方案：

- meta 启动带 `-Dmcbridge.meta.skip.minecraft.inject=true`，`MainTransformer` 不再改 `Minecraft`；
- `FabricEntrypointTransformer` 在 `Minecraft.<init>` 的 `handler$...$setFullscreen` 回调方法入口插入 `Hook.metaClientConstructed()V`；
- 该方法只做一次 client 入口调用，避免构造器中间态。

### 4. meta agent 与 Fabric API 类加载隔离

- 新增 `mcbridge-agent-meta.jar`：`pack_agent.py` 在 `MCBRIDGE_PACK_META=1` 时不打包 `out/fabricapi`、`out/forgeapi` 桩，避免 system loader 用桩类遮蔽真实 Fabric API（例如 `PlayerBlockBreakEvents.CANCELED`）。
- `ModLoader.appendFabricMixinClassesToSystem` 从 `fabric-api` 外层 jar 的嵌套模块中抽取 `net/fabricmc/fabric/**`，生成 `nested/fabric-mixins-bridge.jar` 挂到 system classpath；本次 2071 个 class。
- bridge jar 内 class 统一 `ClassFile.makeClassPublic`，解决 `BlockStateModel cannot access its superinterface BlockStateModelMixin` 的 `IllegalAccessError`。
- meta 模式跳过 `Hook.initFabricRecipe()`，避免和 `fabric-recipe-api-v1` 自己的 `main` 入口重复注册 `fabric:all`。

## 实测结果

最终 v0.1.18 构建在 `E:\Minecraft\.minecraft\versions\26.3` 实测（同一次运行）：

```text
[meta] fabric adapter: mods=64 entrypoints=21 mixin_configs_registered=82 namespace=official
[meta][fabric] preLaunch entrypoints=1
[meta][fabric] main entrypoints=21
[meta][fabric] client entrypoints=18 gameInstance=net.minecraft.client.Minecraft
[tacz] client assets reload ok=12 skip=2 fail=0 gunDisplay=true
Prepared gun pack sync: 259489 bytes -> 32862 compressed bytes, 1 part(s)
SuperPlayer[local:E:86be61b7] logged in with entity id 59 at (2.5, 69.0, 6.5)
[TaCZ Workbench Sync] 212 table recipes from server; tacz namespace: received 203
  (gun=70, attachments=107, ammo=25), decoded 203; 4 workbenches
```

- `preLaunch`、`main`、`client` 三段入口全部执行，没有 `main entrypoints failed` / `client entrypoints failed`。
- 之前的 `Registry is already frozen (tacz:target_hit)` 与 `BlockStateModelMixin` 的 `IllegalAccessError` 均未再出现。
- 进入世界，TACZ 枪包同步完成，物品栏 203 个 TACZ 物品（70 枪、107 配件、25 弹药）解码成功，4 个工作台配方可用。
- 主菜单水印 `ModWeft v0.1.18`。
- 另一次长时间运行从 07:50 持续到 09:01，世界内正常游玩约 70 分钟；结束时是 Doubao 客户端崩溃导致窗口最小化，游戏报 `Cannot acquire minimized window`，不是 ModWeft 崩溃，也没有新增 crash report。

## 已知限制

- **Iris 光影仍不能开**：`enableShaders=false` 可正常加载 Iris；开启光影后 TACZ 的 `tacz:pipeline/illuminated_cutout_hand` 仍会触发 `no attachment group for hand_cutout`。属于 Iris / TACZ 上游兼容问题。
- **ModMenu 认为 TACZ 的 `ModMenuApi` 实现损坏**：日志有 `Mod tacz provides a broken implementation of ModMenuApi` 的 NPE，不影响游戏和 TACZ 本身。
- **TACZ 部分音效缺失**：`Missing tacz_sounds resource ... m1014/cloth_move_3.ogg`，属于枪包资源不完整，不影响枪械与 HUD。
- 仍保留 `ModLoader` 自定义解析作为非 meta 路径的回退；meta 路径已经由真实 `FabricAdapter` 接管。

## 证据

| 文件 | 字节 | SHA256 |
|---|---:|---|
| `docs/evidence/fabric-v0118-world.png` | 1,425,321 | `EBEB607294CD1B7CF518CEA8C16AB360C0BD1D83B0FAE845D819B43A5F2744C1` |
| `docs/evidence/fabric-v0118-title.png` | 2,107,922 | `1B7C6F3345C39FAA5FCE1BF448ACEDC5334B3F663D6D3DDD49BF98D3EDC15750` |
| `docs/evidence/fabric-v0118-host.log` | 218,417 | `6618C1D0902820C51F9232FD246FCB46DDE7E1706BC6B27728ED45F251A5E089` |

`fabric-v0118-world.png` 为进入世界后的第一人称 M1014、TACZ HUD 与物品栏；`fabric-v0118-title.png` 为主菜单 `ModWeft v0.1.18` 水印；两张图与 `fabric-v0118-host.log` 来自同一次 v0.1.18 运行。

## 发布资产

| 资产 | 字节 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 3,025,408 | `C90B674E7D31A75583F97B59515E84338952CF57EFC0F58473AE73CFC6A2E6CD` |
| `mcbridge-agent.jar` | 2,975,597 | `408DC37A3BDE700361492A8BB175904127945FE99261DADDBBA3EFA909456D53` |
| `mcbridge-agent-meta.jar` | 2,911,376 | `28B52E7C31995899D92B4E2C6BD26ACA3FE99D08DF18D1A2DAA5736116636CD1` |
| `mcbridge-stubs.jar` | 21,977 | `69A184B500E67FA22E41B33E34430E22D90EB61AC7F83D3F9D098E739A4BDA0A` |
| `mcbridge-meta.jar` | 33,945 | `680A2C5BDA836C9C28C381C4BBEBE2B3049C5846E23CB285054926CDC807FB6F` |
| `mcbridge-fabric-adapter.jar` | 11,128 | `DFB699A4E2F3160DAE35220E3B39160BEAF1F2B132B89A65130C3AF1689C349C` |
| `mcbridge-neoforge-adapter.jar` | 5,976 | `0C41141F5A24A9A92BD98AAE096D700F3B9E041BF42DD7608F14784A37C5C506` |
| `mcbridge-fabric-guest.jar` | 378,512 | `C71B844D103117A70CCEF1AEC043D29B2C7E452324894072D36D3B57A2D5D07E` |
| `mcbridge-fabric-bootstrap.jar` | 2,493 | `15ED363347F6FE810D514D5EBB7D349E5DD6D8485F1814C024DC495E6D26F6B2` |
| `phase4probe-1.0.0.jar` | 2,087 | `4ADFF5F4661D9ECE192CD51F645DEB3429D95244C85440519A420D24E88359F5` |

`fabric-v0118-world.png`、`fabric-v0118-title.png`、`fabric-v0118-host.log` 也作为 Release 资产上传，哈希见上方“证据”表。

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
-javaagent:<versionDir>\mcbridge\mcbridge-agent-meta.jar
```

安装后 `install.json` 的 `installerVersion` 应为 `0.1.18`。

## 发布复核

- Release：`https://github.com/NVP12100F/modweft/releases/tag/v0.1.18`，id `479052568`，13 个资产，`draft=false`，`prerelease=false`。
- 已用匿名 `releases/download/v0.1.18/...` 下载全部 13 个资产并复核：大小、SHA256 均与上方表格一致，资产状态均为 `uploaded`。
- 复核时间：2026-12-12。
