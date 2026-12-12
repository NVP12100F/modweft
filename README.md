# ModWeft

**把 Fabric、Forge、NeoForge 三种模组织进同一个 Minecraft 进程。**

> *weft*（纬线）是织布时横向穿过经线的那根线。Fabric 本身就叫"布"，这里借它做名字：不替换任何一家加载器，而是在类加载层把三家的模组接到同一套运行时上。

这是一个**研究型原型**，不是可直接分发的整合包加载器。它用 `-javaagent` 在网络/类加载层改写字节码，让三套模组的入口、注册、Mixin、Access Widener 在同一个 JVM 里共存。

---

## 它现在能做什么

在 Minecraft 26.3 + JDK 26 上实测（每项都是真实启动、真实进世界、真实截图）：

| 场景 | 结果 |
|---|---|
| Fabric 10 个常用 Mod（Lithium / FerriteCore / EntityCulling / ImmediatelyFast / AppleSkin / ModMenu / MouseTweaks / Jade / VeinMiner / Continuity） | **10/10** 进世界并截图 |
| Forge 10 个常用 Mod（GeckoLib / Iceberg / TerraBlender / Xaero / Spark / FastIPP / ForgeConfigAPIPort / Cherished Worlds / MouseTweaks / NoChatReports） | **10/10** 进世界并截图 |
| NeoForge 10 个常用 Mod | **10/10** 进世界并截图 |
| 三加载器混加 9 个 Mod（Fabric + Forge + NeoForge 同目录、同进程） | **9/9** 进世界并截图 |
| 暮色森林 Re26（Twilight Forest 4.8.4216） | 真实传送门双向、连续行走、截图、退出重开；首次建门 23 秒，同门复用 2 秒 |
| Sodium Fabric 0.9.4（+ fabric-api） | 进世界、Sodium 区块渲染器接管、截图 |
| Iris Fabric 1.12.3+mc26.3（+ Sodium） | 7 个 Iris mixin 配置真实 apply（136 条 `mixins.iris.*`）；进入标题界面；`enableShaders=true` + ComplementaryReimagined r5.10.1 可进世界并正常渲染第一人称 TACZ 枪械 |
| Iris 设置界面 | ModMenu 的 Iris “配置”按钮可用，点击进入 Iris 光影包选择/设置界面（`ShaderPackScreen`）；同时暴露 `sodium:config_api_user` 入口 |
| 进入世界（服务端同步） | Fabric Networking 的 `PacketListenerExtensions` 已挂到 `ServerGamePacketListenerImpl`；ForgeConfigAPIPort 的配置同步不再 `ClassCastException`；Sodium 的 `ChunkSectionsToRender` 构造器访问错误已消除 |
| Fabric 完整生命周期（TACZ / Sodium / Iris / Fabric API 共 64 个 mod） | **21 个 `main` 入口 + 18 个 `client` 入口全部执行**，进入世界并加载 TACZ 枪包 |
| 主菜单水印 | 右下角显示“已修改 / ModWeft v0.1.19”，位于“退出游戏”按钮下方、版权行上方 |
| 主基线 / 进世界基线断言 | 106 项 / 87 项，全部通过 |
| 原版加载画面字标 | 在 `LoadingOverlay` 内嵌 `ModWeft`，使用原版 `ascii.png` 字模，白字居中、随加载页淡出；不另开窗口 |

"进世界"不是加载到主菜单就算：测试会创建世界、在服务端线程断言注册表/方块状态/配方/实体，再由客户端截图取证。

## 原理（一句话版）

三家加载器在 JVM 层面互斥，冲突点在主类入口、类转换链、模组发现和 JPMS。ModWeft 不选边：

1. `-javaagent` 在 `Main` 之前接管，装一个 `ClassFileTransformer`；
2. 自己解析 `fabric.mod.json` / `mods.toml` / `neoforge.mods.toml`，把三类模组都当"待加载单元"；
3. 在字节码层补上各家运行时期望的东西：入口调用、注册窗口、Mixin 注入、Access Widener、Forge 的 `@Mod` 构造器注入和事件总线、Fabric 的 entrypoint 与 attachment 方法；
4. 给 `net.fabricmc.*`、`org.spongepowered.asm.*`、`net.minecraftforge.*` 提供最小桩，让模组类能通过校验和链接，而不是把整家加载器搬进来。

细节见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)，实测与失败案例见 [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md)。

## 快速开始

不想自己构建的话，直接下 [Releases v0.1.19](https://github.com/NVP12100F/modweft/releases/tag/v0.1.19) 里的 `ModWeftInstaller.exe`，双击运行；也可以只拿 `mcbridge-agent.jar` 与 `mcbridge-stubs.jar` 手动启动。

### 安装器（Windows）

`ModWeftInstaller.exe` 是单文件 WinForms 安装器，agent 和 stubs 已经嵌在 exe 里：

1. 选择 `.minecraft` 游戏目录
2. 选择要修改的原版版本（默认 `26.3`）
3. 选择模组目录（默认 `<gameDir>\mods`）
4. 点“安装 ModWeft”
5. 在启动器里直接选原版 `26.3` 启动

安装器直接修改原版 `26.3` 的版本 JSON，首次安装自动备份为 `26.3.json.modweft.bak`；不会新建 `<版本>-modweft` 配置，也不复制版本 jar。卸载会移除 ModWeft 的 `-javaagent`、`-Dmcbridge.gameDir` 和 `mcbridge` 下的 agent/stubs/清单，保留版本配置与模组。也支持 CLI：

```powershell
.\ModWeftInstaller.exe --cli --install --game-dir "E:\Minecraft\.minecraft" --version "26.3" --mods-dir "E:\Minecraft\.minecraft\mods"
.\ModWeftInstaller.exe --cli --verify --game-dir "E:\Minecraft\.minecraft" --version "26.3"
.\ModWeftInstaller.exe --cli --uninstall --game-dir "E:\Minecraft\.minecraft"
```

### 前置

- Windows（脚本是 PowerShell；核心 agent 本身是纯 Java，可移植）
- JDK 26（`java` / `javac` / `jar`）
- Python 3（打包 jar、启动器）
- 一份可启动的 Minecraft 26.3 实例（含 libraries、assets）与你想测的模组
- 本项目**不包含**任何 Mojang 代码、模组 jar 或反编译产物

### 配置路径

不想改脚本就设环境变量：

```powershell
$env:MCBRIDGE_MC_DIR     = "D:\mc\.minecraft"   # 默认 E:\Minecraft\.minecraft
$env:MCBRIDGE_MC_VERSION = "26.3"
$env:MCBRIDGE_JDK_BIN    = "C:\jdk26\bin"       # 默认 E:\java26\bin
$env:MCBRIDGE_PYTHON     = "python"
```

### 构建

```powershell
pwsh -NoProfile -File .\build.ps1
```

产物：`out\jars\mcbridge-agent.jar`（含内嵌 Mixin 运行时）、`out\jars\mcbridge-stubs.jar`（26 个桩类）。默认会同步一份到 `$MCBRIDGE_MC_DIR\mcbridge\`；加 `-SkipDeploy` 只构建。

安装器用 .NET Framework 4.x 的 `csc.exe` 编译，不需要 `dotnet`：

```powershell
pwsh -NoProfile -File .\installer\build.ps1 -SkipAgentBuild
```

产物：`out\installer\ModWeftInstaller.exe`（agent / stubs 已嵌入）。

### 启动

```powershell
python .\launcher\crossloader.py launch 26.3 `
  --game-dir "$env:MCBRIDGE_MC_DIR" --username Steve --java "$env:MCBRIDGE_JDK_BIN\java.exe" `
  --jvm-arg=-javaagent:<repo>\out\jars\mcbridge-agent.jar=<mods 目录>
```

`<mods 目录>` 是本次要加载的模组目录，三种加载器的 jar 可以混在一起。平台默认 `auto`，也可显式：

```powershell
--jvm-arg=-Dmcbridge.platform=fabric|forge|neoforge|auto
```

进入游戏后：

- `-Dmcbridge.openworld=1` 自动建/进测试世界
- `-Dmcbridge.screenshot=1` 进世界后截图
- `-Dmcbridge.normalworld=1` 用普通世界而不是超平坦测试台
- `-Dmcbridge.diagnose=1` 把诊断报告写到 `<gameDir>\logs\modweft-diagnose.txt`（见下）
- `-Dmcbridge.vanillaSplash=false` 关闭原版加载画面里的 ModWeft 字标（默认开启）
- `-Dmcbridge.splash=true` 启用旧的独立 Swing 加载页用于调试（默认关闭）
- `-Dmcbridge.splash.hold=1200` 旧 Swing 加载页在标题界面就绪后保留的毫秒数

## 仓库结构

```
src/
  agent/         premain、转换器、Hook、ModLoader、注解注入、资源包桥
  bridgemap/     ClassFile：常量池/方法体/分支/StackMap 的字节码手术
  fabricstub/    net.fabricmc.* 桩
  mixinstub/     org.spongepowered.asm.* 桩
  forgeapi/      net.minecraftforge.* / FML 最小运行期 API
  fabricapi/     最小 Fabric API 运行期桩
  hello/         测试模组：真实注册、进世界、截图、行走、传送门
  ...            各类加载器/元数据/Mixin/jar-in-jar 的最小复现样本
launcher/        配套启动器（装版本、拼 classpath、隔离进程日志）
*.ps1            构建、验收、兼容性矩阵脚本
docs/            架构与实测记录
```

`src` 里的 `moda/modb/loaderA/...` 不是玩具：每一个都是某个具体兼容问题的**最小复现**，矩阵脚本靠它们回归。

## 测试

```powershell
pwsh -NoProfile -File .\verify.ps1          # 主菜单 + 资源/注册基线
pwsh -NoProfile -File .\verify-world.ps1    # 进世界 + 服务端断言 + 截图
pwsh -NoProfile -File .\test-known10.ps1    # Fabric 10 Mod 矩阵
pwsh -NoProfile -File .\test-forge10.ps1 -Loader forge
pwsh -NoProfile -File .\test-forge10.ps1 -Loader neoforge
pwsh -NoProfile -File .\test-mixed3.ps1     # 三加载器混加
pwsh -NoProfile -File .\test-twilight.ps1   # 暮色森林；-Reload 复用存档
```

脚本会真实启动游戏、等待日志断言、杀进程、写 `results\<场景>\summary.json`。不要并行跑多个实例，它们会抢同一个日志和存档。

每个发布产物的实测结果记在 [docs/EVIDENCE.md](docs/EVIDENCE.md)：矩阵、暮色、87 项进世界断言、诊断输出，以及当轮踩到的环境问题。

## 排障与诊断

类路径出问题时，不要只盯着一行 `NoClassDefFoundError`。某个类第一次引用到缺失的桩时，agent 会直接打印它和引用者：

```
[agent][missing] net/fabricmc/api/DoesNotExist  <- com/example/BrokenMod (mods/brokenmod-1.0.0.jar)  [not on classpath; add a stub or ship the dependency]
```

读法是：`BrokenMod` 引用了桩 `DoesNotExist`，而它不在 classpath 上。默认最多打印 40 条，之后折叠。

启动加 `-Dmcbridge.diagnose=1` 会每 10 秒（以及退出时）把快照写到 `<gameDir>\logs\modweft-diagnose.txt`，包含：

- 每个加载器认了哪些 mod：`[fabric]` / `[forge]` / `[neoforge]` 分组，含 id、版本、jar
- 每个被改写的类打了几次补丁、字节数净增减
- Mixin 统计（目标类 / hook / redirect / modifyarg / 接口桥）与扫描期问题清单
- 缺类清单，每条带引用者和所属 jar

运行期未捕获的 `NoClassDefFoundError`、`NoSuchMethodError`、`IllegalAccessError` 等也会被翻译成"缺什么 + 声明在哪个 jar + 被谁引用"，并打印前 5 个非 JDK 栈帧，不用再对着混淆栈猜。

代价：常态启动多做一遍 11k 类的单趟扫描，实测约 0.3–0.75 秒；落盘只在诊断模式开启时发生。

## 已知限制

- **研究原型**，不是生产级加载器。Windows 脚本、固定 26.3、路径假设都还在。
- **Mixin 已换成真实 SpongePowered Mixin 0.8.7**：`@Inject`（HEAD/TAIL/RETURN/INVOKE/FIELD、cancellable、CallbackInfoReturnable）、`@Redirect`（方法/静态/字段）、`@ModifyArg`、`@ModifyVariable`、`@ModifyConstant`、`@ModifyArgs`、`@Shadow`、`@Accessor`、`@Invoker`、`@Overwrite`、构造器注入都已在真实启动中实测；MixinExtras 0.5.4 的 `@WrapOperation` 也已跑通。`-Dmcbridge.mixin=legacy` 可回退旧路径。
- MixinExtras 的 `@ModifyArgs` 等合成类由 ModWeft 在目标类转换后主动定义；极少数依赖自定义 `IClassGenerator` 的 Mixin 扩展仍可能不兼容。
- Forge 能力系统只做了 TF 等模组实际用到的子集（例如 `ICapabilitySerializable` 仍未补全）。
- Fabric attachment 只桥了 `getAttached/setAttached/hasAttached`，没有 NBT 持久化与同步。
- 暮色森林的首次建门做了性能裁剪（`loadSurroundingArea` 1×1、落点扫描 16→4），极端地形会更早走 fallback。
- Lithium 在混加场景是降级运行：区块锁、tick、实体导航等优化被跳过。
- **Iris + TACZ 光影**：v0.1.19 已实测 `enableShaders=true` + ComplementaryReimagined r5.10.1，第一人称 TACZ 枪械正常渲染；其他 shaderpack 的 attachment plan 布局尚未逐一验证。
- **ModMenu / TACZ 上游问题**：TACZ 的 `ModMenuApi` 在缺少 `cloth-config` 时返回 null，ModMenu 21 会打印 `broken implementation of ModMenuApi` 的 NPE；不影响游戏。
- **TACZ 默认枪包音效**：`m1014/cloth_move_3.ogg` 引用存在但文件缺失，属于枪包资源问题，不影响枪械与 HUD。
- 不提供盗版/离线账号支持以外的东西；请自备正版游戏与合法模组。

## 为什么做这个

三家加载器各自都很成熟，但它们的存在方式决定了"混装"不是配置问题：入口、转换链、元数据、模块系统四层都冲突。现实里的方案通常是"选一家，另一家模组用 Connector 转"。这个项目想验证另一条路：**不改模组、不搬加载器，只在类加载这一层把缺的接口和方法补齐**，到底能走多远。

目前走到：常用优化/信息类模组可以同日而语，暮色森林这种带 Access Widener、Attachment、自定义传送门的大型内容模组也能真实进出；Mixin 已由真实 SpongePowered Mixin 接管，标准注入族和 MixinExtras 都跑通；Iris 1.12.3+mc26.3 的 shaderpack 已能加载并渲染 TACZ 第一人称枪械。再往上（Forge 能力系统全量、跨加载器事件总线）还没打穿。

## License

MIT，见 [LICENSE](LICENSE)。仓库不含 Minecraft、Fabric、Forge、NeoForge 或任何第三方模组的代码与资源；运行需要你自行拥有的游戏与模组。

---

### English

ModWeft is a research prototype that loads Fabric, Forge and NeoForge mods inside a single Minecraft 26.3 process by rewriting bytecode at class-load time via `-javaagent`. It ships no game or mod code, only a transformer, minimal API stubs, and a test harness. Verified: 10/10 Fabric mods, 10/10 Forge mods, 10/10 NeoForge mods, 9/9 mixed, and Twilight Forest with real portals, walking, screenshots and world reload. Expect a prototype: Windows-first scripts, partial Mixin/capability coverage, and known performance trade-offs documented in `docs/`.
