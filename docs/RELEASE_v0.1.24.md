# ModWeft v0.1.24 — NeoForge FML 模块层的读取侧

这一版补上四条残留里的最后一条：NeoForge 的 FML 模块层（`net.neoforged.fml.ModList`）。

## 范围：只补读取侧

真实 FML 的模块层负责发现模块化 jar、解析依赖、排序、生成 `ModFile`/`ModContainer`，再交给 `ModList`。ModWeft 不跑这套流程——它自己扫 jar、自己解析 `neoforge.mods.toml`。

所以这一版做的是另一半：**模组读 `ModList` 时，能读到真是存在的模组清单**。

之前的状态：

- `net.neoforged.fml.ModList` 根本不存在，模组一调 `ModList.get().isLoaded("xxx")` 就 `NoClassDefFoundError`
- `ModContainer.getModInfo()` 返回 `Object`，和真实签名 `IModInfo` 对不上
- `FMLLoader` 只有 `getCurrent()/getDist()/isProduction()`

现在：

| 调用 | 返回 |
| --- | --- |
| `ModList.get().size()` | 已加载模组数 + `minecraft` + `neoforge` |
| `ModList.get().isLoaded(id)` | 真实布尔值 |
| `ModList.get().getMods()` | 每个模组一条 `IModInfo` |
| `ModList.get().getModContainerById(id)` | `Optional<ModContainer>` |
| `ModContainer.getModInfo().getVersion()` | 真实 `ArtifactVersion`（元数据里的版本号） |
| `FMLLoader.getCurrent().getLoadingModList()` | 与 `ModList.get()` 同一个实例 |

## 改了哪些文件

- `src/forgeapi/net/neoforged/neoforgespi/language/IModInfo.java` — 新建。只声明最常读的六项：`getModId` / `getDisplayName` / `getDescription` / `getVersion` / `getNamespace` / `getModProperties`。`getOwningFile()` / `getLoader()` / `getDependencies()` 这些依赖模块系统的没声明，模组不调用就不会解析。
- `src/forgeapi/net/neoforged/neoforgespi/language/SimpleModInfo.java` — 新建。版本用 `DefaultArtifactVersion`。
- `src/forgeapi/net/neoforged/fml/ModList.java` — 新建。单例 + `clear()` + `install(id, displayName, version)` 三个入口，其余是真实 API 形状的读方法。
- `src/forgeapi/net/neoforged/fml/ModContainer.java` — 重写。`getModInfo()` 返回 `IModInfo`；保留无参构造给旧桩和 `INSTANCE`。
- `src/forgeapi/net/neoforged/fml/loading/FMLLoader.java` — 加 `getLoadingModList()` / `getCurrentLoadingModList()`。
- `src/agent/mcbridge/agent/ModLoader.java` — 新增 `installNeoModList()`，在 `startAll()` 里 `runEntries` 之后、`fireNeoRegisterEvents()` 之前调；新增 `DISPLAY_NAMES`（fabric 取 `name`，forge 取 `displayName`）。
- `build.ps1` — forgeapi 编译 classpath 加 `maven-artifact-3.10.0.jar`；新探针模块 `fmlprobe`；agent 依赖 jar 加 `maven-artifact`。

## 两个踩到的坑

**1. NeoForge 模组的版本号从来没进 `VERSIONS`。**
`VERSIONS.put` 只在 Fabric 的 `fabric.mod.json` 分支里（第 1457 行附近）。Forge/NeoForge 走 `loadForgeJar`，那条路从头到尾没写版本。所以第一次实测时 `ModList installed 1 mod(s)`，`isLoaded(fmlprobe) = false`——清单里只有那个碰巧走 Fabric 解析的模组。现在 `loadForgeJar` 解析出 `modId` 后立刻写 `VERSIONS` 和 `DISPLAY_NAMES`。

**2. 游戏运行时 classpath 里没有 `maven-artifact`。**
第一次跑探针，`ModList.<clinit>` 直接抛 `ClassNotFoundException: org.apache.maven.artifact.versioning.ArtifactVersion`，整个类变成 `NoClassDefFoundError: Could not initialize class net.neoforged.fml.ModList`。原因是 `IModInfo.getVersion()` 的返回类型来自 Maven 的 artifact 库，而它只在 FML 自己启动时才在 classpath 上。解法是把 `maven-artifact-3.10.0.jar` 当 agent 依赖 jar 一起打包（`pack_agent.py` 的 deps 参数），premain 时追加进 system classpath。

## 实测

```
[loader] ModList installed 2 mod(s): [fmlprobe, hello]
[fmlprobe] ModList.size = 4
[fmlprobe] isLoaded(fmlprobe) = true, isLoaded(mcbridge_no_such_mod) = false
[fmlprobe] container id = fmlprobe, version = 1.0.0
[fmlprobe] getMods().size = 4, every entry has id+version = true
[fmlprobe] FMLLoader.getLoadingModList() == ModList.get() = true, isProduction = false
[fmlprobe] result = PASS
```

`ModList.size = 4` = `minecraft` + `neoforge` + `fmlprobe` + `hello`。完整日志：`docs/evidence/neo-fmlprobe-v0124.log`。

回归（同一版本号，水印 `ModWeft v0.1.24`）：

| 目标 | 加载器 | 结果 | 耗时 |
| --- | --- | --- | --- |
| AppleSkin | NeoForge | PASS，进世界 + 截图 | 122.2s |
| Lithium | Fabric | PASS，进世界 + 截图（`partial(5)` 是既有降级） | 142.5s |

日志：`docs/evidence/neo-appleskin-v0124.log`、`docs/evidence/fabric-lithium-v0124.log`。

## 产物

| 文件 | 字节 | SHA-256 |
| --- | --- | --- |
| ModWeftInstaller.exe | 3124224 | `30102425A4E42822E8ED309E8C26FFC7FC7A3A02E5105BC0E27B063AA4D7D3FC` |
| mcbridge-agent.jar | 3074426 | `CE2DB1A2491D0206FA274B262D8069403991AD67E2D7505AA49054062A7520D9` |
| mcbridge-agent-meta.jar | 2976566 | `23C305DFE0EDC472F50B8777DF7B63112314C8AFBD1EF0558E6A009705FCAAEB` |
| mcbridge-stubs.jar | 21977 | `BADC51E435C11DDBC08CD5BB35A32179BF7FA18DA42C9BC4A20D07D3C54CB3FF` |
| mcbridge-fabric-adapter.jar | 11128 | `D9D7F2F130E5847B398D30C7D3CFEA91E268626C8F4A9ABED4EA9D9FEB06A960` |
| mcbridge-neoforge-adapter.jar | 5976 | `D02E83441B0BA4CAC2B0D06D385B0C61B3C85030B485B0F3605AB5C34F495DA2` |
| mcbridge-fabric-guest.jar | 378512 | `A852DAC0002116EC3E5F6FBB1AF4327C7F68F545EFB1354FCB3250CDDCA72351` |
| mcbridge-fabric-bootstrap.jar | 2493 | `26030AB6110934A516600385DA34168AFD6C0C190F22DB5EB801D33BA59546BF` |

## 仍然没做

- 真实的模块发现：`IModLocator` / `IModProvider` / 模块化 jar，一个都没实现。
- 依赖校验：缺依赖、版本冲突不会在启动时被拒绝，FML 的加载错误界面也不存在。
- `IModFileInfo` / `ModFileScanData` / `getDependencies()`：`getModFileById()` 恒返回 null，`getModFiles()` 恒空。