# ModWeft

在同一个 Minecraft 26.3 进程里加载 Fabric、Forge、NeoForge 模组。

不改模组 jar，不安装完整的 Fabric/Forge/NeoForge 加载器，也不把 Forge 模组转成 Fabric 模组。ModWeft 用 `-javaagent` 在类加载阶段改字节码，把三家加载器需要的东西补上。

**当前版本：v0.1.24。这是一个研究原型，不是生产级加载器。**

它不是整合包，不包含 Minecraft、Fabric、Forge、NeoForge 或任何第三方模组的代码和资源。

## v0.1.24 修了什么

- NeoForge 的 FML 模块层补上了读取侧：`ModList.get()` / `isLoaded` / `getMods` / `getModContainerById` / `FMLLoader.getLoadingModList()` 现在返回真实模组清单（id、显示名、版本），不再是空表。
- NeoForge 模组的版本号之前没有进 `VERSIONS`（只有 Fabric 那条路会写），`ModList` 填表时拿不到，已修。
- 版本对象用真实的 `org.apache.maven.artifact.versioning.ArtifactVersion`，`maven-artifact` 随 agent 打包进 classpath——游戏运行时本身不带它。
- 实测：`mods-neoforge10/fmlprobe` 打印 `ModList.size = 4`、`isLoaded(fmlprobe) = true`、`container version = 1.0.0`、`result = PASS`，见 `docs/evidence/neo-fmlprobe-v0124.log`。

## 之前几版修了什么

- NeoForge 10 个常用模组现在 10/10 通过，MouseTweaks 的 `ScreenEvent` 类缺失已补。
- NeoForge 的 `accesstransformer.cfg` 现在会真正应用，AppleSkin 不再因为 `DebugScreenEntries.register` 是 private 抛 `IllegalAccessError`。
- NeoForge 事件总线补了优先级、取消、`@SubscribeEvent` 扫描和生命周期派发。
- NeoForge `RegisterEvent` 现在会对 95 个注册表派发。
- AppleSkin 需要的 `RenderTooltipEvent.GatherComponents` 已补，工具提示监听器不再 `NoClassDefFoundError`。
- Fabric `SERVER_STARTING / SERVER_STARTED / SERVER_STOPPING / SERVER_STOPPED` 四个事件现在都会派发，实测日志见 `docs/evidence/fabric-lifecycle-v0121.log`。
- Fabric 客户端 `CLIENT_STOPPING` 在 JVM 退出时派发。
- NeoForge 能力系统已补：`BlockCapability` / `ItemCapability` / `EntityCapability` / `RegisterCapabilitiesEvent`，`Level` / `BlockEntity` / `ItemStack` / `Entity` 上的 `getCapability` 通过接口默认方法解析，实测见 `docs/evidence/neo-capability-v0122.log`。
- Fabric attachment 现在会跟着实体存读档：`Entity.saveWithoutId` / `load` 上各挂一个钩子，序列化交给 Fabric 自己的 `AttachmentSerializingImpl`，实测见 `docs/evidence/fabric-attachment-v0123.log`。

## 现在能做什么

以下都是 Minecraft 26.3 + JDK 26 上真实启动、真实进世界、真实截图的结果：

- Fabric 10 个常用模组：10/10 进世界
- Forge 10 个常用模组：10/10 进世界
- NeoForge 10 个常用模组：10/10 进世界
- 三家模组混装 9 个：9/9 进世界
- 暮色森林 4.8.4216：传送门双向可用、连续行走、退出重开；首次建门约 23 秒，同门复用约 2 秒
- Sodium 0.9.4：区块渲染器正常接管
- Iris 1.12.3 + ComplementaryReimagined r5.10.1：`enableShaders=true` 能进世界，第一人称 TACZ 枪械、HUD、弹药计数正常
- 主菜单右下角显示 `已修改 / ModWeft v0.1.24`

这里的“进世界”不是停在主菜单。测试会创建世界，在服务端线程检查注册表、方块状态、配方和实体，再由客户端截图。

## 怎么用

最简单的用法：

1. 从 [Releases v0.1.24](https://github.com/NVP12100F/modweft/releases/tag/v0.1.24) 下载 `ModWeftInstaller.exe`。
2. 选择 `.minecraft` 游戏目录。
3. 选择原版版本，默认 `26.3`。
4. 选择模组目录，默认 `<gameDir>\mods`。
5. 点“安装 ModWeft”。
6. 在启动器里选原版 `26.3` 启动。

安装器直接修改原版 `26.3` 的版本 JSON，首次安装会备份为 `26.3.json.modweft.bak`。它不会新建 `<版本>-modweft` 配置，也不会复制版本 jar。

卸载会移除 ModWeft 的 `-javaagent`、`-Dmcbridge.gameDir` 和 `mcbridge` 目录下的 agent/stubs/清单，保留版本配置和模组。

也支持命令行：

```powershell
.\ModWeftInstaller.exe --cli --install --game-dir "E:\Minecraft\.minecraft" --version "26.3" --mods-dir "E:\Minecraft\.minecraft\mods"
.\ModWeftInstaller.exe --cli --verify --game-dir "E:\Minecraft\.minecraft" --version "26.3"
.\ModWeftInstaller.exe --cli --uninstall --game-dir "E:\Minecraft\.minecraft"
```

## 从源码构建

需要：

- Windows
- JDK 26（`java`、`javac`、`jar`）
- Python 3
- 一份能启动的 Minecraft 26.3 实例
- 自己想测的模组

构建 agent 和 stubs：

```powershell
pwsh -NoProfile -File .\build.ps1
```

产物：

- `out\jars\mcbridge-agent.jar`
- `out\jars\mcbridge-stubs.jar`

默认会同步一份到 `$MCBRIDGE_MC_DIR\mcbridge\`。加 `-SkipDeploy` 只构建，不同步。

构建安装器：

```powershell
pwsh -NoProfile -File .\installer\build.ps1 -SkipAgentBuild
```

产物：`out\installer\ModWeftInstaller.exe`。agent 和 stubs 已经嵌在 exe 里。

如果要改路径，设置这些环境变量：

```powershell
$env:MCBRIDGE_MC_DIR     = "D:\mc\.minecraft"
$env:MCBRIDGE_MC_VERSION = "26.3"
$env:MCBRIDGE_JDK_BIN    = "C:\jdk26\bin"
$env:MCBRIDGE_PYTHON     = "python"
```

## 手动启动

不用安装器时，可以直接给 Java 加 `-javaagent`：

```powershell
python .\launcher\crossloader.py launch 26.3 `
  --game-dir "$env:MCBRIDGE_MC_DIR" --username Steve --java "$env:MCBRIDGE_JDK_BIN\java.exe" `
  --jvm-arg=-javaagent:<repo>\out\jars\mcbridge-agent.jar=<mods 目录>
```

`<mods 目录>` 里的 Fabric、Forge、NeoForge jar 可以混在一起。平台默认自动判断，也可以强制指定：

```powershell
--jvm-arg=-Dmcbridge.platform=fabric|forge|neoforge|auto
```

常用启动参数：

- `-Dmcbridge.openworld=1`：自动创建并进入测试世界
- `-Dmcbridge.screenshot=1`：进世界后截图
- `-Dmcbridge.normalworld=1`：使用普通世界，不使用超平坦测试台
- `-Dmcbridge.diagnose=1`：把诊断报告写到 `<gameDir>\logs\modweft-diagnose.txt`
- `-Dmcbridge.vanillaSplash=false`：关闭原版加载画面里的 ModWeft 字标
- `-Dmcbridge.splash=true`：启用旧的独立 Swing 加载页，仅用于调试

## 测试

```powershell
pwsh -NoProfile -File .\verify.ps1          # 主菜单 + 资源/注册基线
pwsh -NoProfile -File .\verify-world.ps1    # 进世界 + 服务端断言 + 截图
pwsh -NoProfile -File .\test-known10.ps1    # Fabric 10 模组矩阵
pwsh -NoProfile -File .\test-forge10.ps1 -Loader forge
pwsh -NoProfile -File .\test-forge10.ps1 -Loader neoforge
pwsh -NoProfile -File .\test-mixed3.ps1     # 三加载器混装
pwsh -NoProfile -File .\test-twilight.ps1   # 暮色森林；-Reload 复用存档
```

测试脚本会真实启动游戏、等待日志断言、杀进程，并把结果写到 `results\<场景>\summary.json`。

不要并行跑多个测试实例，它们会抢同一个日志和存档。

## 原理

ModWeft 不选边，也不把三家加载器完整搬进来。它做四件事：

1. `-javaagent` 在 `Main` 之前接管，安装一个 `ClassFileTransformer`。
2. 自己解析 `fabric.mod.json`、`mods.toml`、`neoforge.mods.toml`，把三种模组都当成待加载单元。
3. 在字节码层补入口调用、注册窗口、Mixin 注入、Access Widener、Forge 的 `@Mod` 构造器注入和事件总线、Fabric 的 entrypoint 和 attachment 方法。
4. 给 `net.fabricmc.*`、`org.spongepowered.asm.*`、`net.minecraftforge.*` 提供最小桩，让模组类能通过校验和链接。

细节见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，实测记录见 [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) 和 [docs/EVIDENCE.md](docs/EVIDENCE.md)。

## 排障

类路径出问题时，agent 会直接打印缺的类、引用它的类，以及它来自哪个 jar：

```text
[agent][missing] net/fabricmc/api/DoesNotExist  <- com/example/BrokenMod (mods/brokenmod-1.0.0.jar)  [not on classpath; add a stub or ship the dependency]
```

默认最多打印 40 条，之后折叠。

加 `-Dmcbridge.diagnose=1` 后，每 10 秒和退出时会写一份诊断快照，包含：

- 每个加载器认了哪些模组，含 id、版本、jar
- 每个被改写的类打了几次补丁、字节数净增减
- Mixin 统计和扫描期问题
- 缺类清单，带引用者和所属 jar

运行期未捕获的 `NoClassDefFoundError`、`NoSuchMethodError`、`IllegalAccessError` 也会被翻译成“缺什么 + 在哪个 jar + 被谁引用”，并打印前 5 个非 JDK 栈帧。

代价是常态启动多一次约 11k 类的扫描，实测约 0.3–0.75 秒；诊断文件只在开启诊断模式时落盘。

## 已知限制

- **这是研究原型，不是生产级加载器。** Windows 脚本、固定 26.3、路径假设都还在。
- Mixin 已换成真实 SpongePowered Mixin 0.8.7，常用注入族和 MixinExtras 0.5.4 的 `@WrapOperation` 已实测；少数依赖自定义 `IClassGenerator` 的 Mixin 扩展仍可能不兼容。
- Forge 能力系统只补了实际用到的子集，例如 `ICapabilitySerializable` 仍未补全。
- NeoForge 的 FML 模块层只补了**读取侧**：`ModList` / `FMLLoader` 返回真实数据，但没有真实的模块发现、依赖排序和 `IModLocator`/`IModProvider`，所以缺依赖不会在启动时被拒绝，也不会出现 FML 的加载错误界面。
- Fabric attachment 会跟着实体存读档（`Entity.saveWithoutId` / `load` 上挂钩子，序列化交给 Fabric 自己的 `AttachmentSerializingImpl`）；跨端同步仍未做。
- 暮色森林首次建门做了性能裁剪：`loadSurroundingArea` 1×1、落点扫描 16→4，极端地形会更早走 fallback。
- Lithium 在混装场景是降级运行，区块锁、tick、实体导航等优化会被跳过。
- Iris 只实测了 ComplementaryReimagined r5.10.1；其他 shaderpack 的 attachment plan 布局没有逐个验证。
- TACZ 的 ModMenu 集成会打印 `broken implementation of ModMenuApi` 的 NPE，原因是缺少 `cloth-config` 时 `getModConfigScreenFactory()` 返回 null；不影响游戏。
- TACZ 默认枪包缺少 `m1014/cloth_move_3.ogg`，部分音效不完整；不影响枪械和 HUD。
- 不提供盗版或离线账号支持；请自备正版游戏和合法模组。

## License

MIT，见 [LICENSE](LICENSE)。仓库不包含 Minecraft、Fabric、Forge、NeoForge 或任何第三方模组的代码与资源；运行需要你自己拥有的游戏和模组。

## English

ModWeft loads Fabric, Forge and NeoForge mods in one Minecraft 26.3 process by rewriting bytecode with a `-javaagent`. It is a research prototype, not a production mod loader. Tested: 10/10 Fabric mods, 10/10 Forge mods, 10/10 NeoForge mods, 9/9 mixed, Twilight Forest portals, Sodium, and Iris + TACZ with shaders enabled.
