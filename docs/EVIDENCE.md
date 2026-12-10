# 发布证据

## v0.1.8 — 修复双 javaagent 与静态 Accessor 崩溃（2026-12-06）

这一版处理用户 15:47 提交的 `Initializing game` 崩溃。根因有两层：PCL 启动脚本在版本 JSON 的 `-javaagent` 之外又追加了一条同 jar 的 `-javaagent`，同一个 agent 把 Sodium 的 Mixin 应用了两遍；同时单 agent 下 `DebugScreenEntriesAccessor` 这类静态访问器没有被 Mixin 改写。修复后，在 **Java 25.0.1（PCL 实际使用的版本）** 上故意保留第二条 agent 启动，能到标题界面且没有原崩溃签名。

### 被测产物

| 附件 | 大小 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 2,944,512 B | `8C8FD0DD738231B610EC70F96DA40D107052479BC443EE880426A7C8268ABCD6` |
| `mcbridge-agent.jar` | 2,907,982 B | `4762382A491F261CC2FE1E26F214A1B063DC978F67F5B62687FE9FBFF9CD902C` |
| `mcbridge-stubs.jar` | 8,463 B | `16D5E77F6090E4CD58A57F8C451713EC73806199F350613F60DCDAAC55DA7CED` |

- 环境：Windows 11，Java 25.0.1 (Microsoft)，Minecraft 26.3
- 安装目标：`E:\Minecraft\.minecraft`
- 最终命令故意保留两条 `-javaagent`，第一条指向 `versions\26.3\mods`，第二条指向全局 `mods`：

```text
-javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\versions\26.3\mods
-javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\mods
```

### 复测结果

完整日志摘录见 `docs/evidence/crash-v018-java25.txt`，关键行：

```text
[agent] duplicate javaagent ignored, first args=E:\Minecraft\.minecraft\versions\26.3\mods, duplicate args=E:\Minecraft\.minecraft\mods
[mixin] apply sodium-common.mixins.json:features.gui.hooks.debug.DebugScreenEntriesAccessor from mod (unknown) from net.minecraft.client.gui.components.debug.DebugScreenEntries
[splash] title screen first frame
```

- `mixin apply`：74 条，去重后仍为 74 条（修复前是 36 条、去重 18 条）
- `Config not yet available`、`sodium entrypoint threw`、`Minecraft Crash Report`、`InvalidMixinException`、`MixinApplyError`：0 条
- 窗口标题：`Minecraft 26.3`
- 诊断报告：`java : 25.0.1 (Microsoft)`，0 crash

### 修复点

- `Agent.premain` 用 `mcbridge.agent.active` 做幂等保护：第二个同 jar 的 `-javaagent` 只打印提示并返回，不安装 transformer、不扫描第二套 mods。
- `MixinBridge` 不再跳过 `*Accessor` / `*Invoker` 处理类，交给 Mixin 的 `MixinCoprocessorAccessor` 改写接口桩；`DebugScreenEntriesAccessor` 现在真正 apply 到 `DebugScreenEntries`。
- `MixinBridge` 跳过 `java/`、`javax/`、`jdk/`、`sun/`、`com/sun/`、`org/apache/logging/`、`org/slf4j/`，避免 Java 25 的 `Common-Cleaner` 在 `ZipFile` 清理时进入 Mixin 配置加载并与主线程互锁。

### Release 与资产核对

- Release：`https://github.com/NVP12100F/modweft/releases/tag/v0.1.8`，release id `471022475`，prerelease
- 资产 id：`ModWeftInstaller.exe` `840131839`；`mcbridge-agent.jar` `840132206`；`mcbridge-stubs.jar` `840132439`
- 已用匿名 `releases/download/v0.1.8/...` 下载三件产物并复核：大小、SHA256 与本页表格一致，状态 `uploaded`

## v0.1.7 — 安装器直接修改原版 26.3（2026-12-06）

这一版按“只改原版 26.3，不新增版本”重做安装器：安装时直接把 `-Dmcbridge.gameDir` 与 `-javaagent` 写进 `versions\26.3\26.3.json`，不创建 `<版本>-modweft` 配置，也不复制 `26.3.jar`；首次安装前自动备份原 JSON，卸载可移除安装项。

### 被测产物

| 附件 | 大小 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 2,944,000 B | `2D1E2932BC48CC4CD33B0701E14AD4D2C00787F1D920CCA5D0C344AFC8323C7C` |
| `mcbridge-agent.jar`（嵌入 exe） | 2,907,588 B | `153D10475D9FFEE863902A56EDFD1596B121EA1B67DE25583C11353EE483649F` |
| `mcbridge-stubs.jar`（嵌入 exe） | 8,463 B | `EF1B4B757989A3D281D162F9565FCA3A72FCA9EDB885A997866F3D95DAF9D66A` |

- 构建：`pwsh -NoProfile -File .\installer\build.ps1 -SkipAgentBuild`（.NET Framework 4.x `csc.exe`，不需要 `dotnet`）
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 安装目标：`E:\Minecraft\.minecraft`
- 修改的原版：`versions\26.3\26.3.json`；模组目录：`E:\Minecraft\.minecraft\mods-modweft-test`

### 安装结果

- 原 JSON 备份：`versions\26.3\26.3.json.modweft.bak`，64,833 B，SHA256 `7D7F5E742450993306F169F9EAEFFE60EEBBD8C366E6A6E85EA90F0A9AE6F8B8`，mtime 保持 `2026-12-03 22:23:20`
- 修改后的 JSON：43,707 B，SHA256 `56F553EBDB2B3AE4DC7EC09BFE78590E2940CF4DD841F693E46FC40E6C8D14C2`
- `id` 仍为 `26.3`；`arguments.jvm` 19 项，包含且仅包含一条：
  `-Dmcbridge.gameDir=E:\Minecraft\.minecraft`
  和一条：
  `-javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\mods-modweft-test`
- 安装后 `versions\26.3-modweft-installer\` 不存在；安装器没有新建任何版本目录；清理旧测试配置后 `versions` 下为 14 个目录；原版 `26.3.jar` 未被复制或改写
- 旧测试安装目录 `26.3-modweft-installer` 已在测试前清理

### 安装 / 检查 / 卸载

`docs/evidence/installer-cli-v017.txt` 保存完整循环，关键结果：

```text
== install ==
exit=0
安装完成（直接修改原版，没有新建版本）。
  版本    : 26.3
  配置 JSON: E:\Minecraft\.minecraft\versions\26.3\26.3.json
  备份    : E:\Minecraft\.minecraft\versions\26.3\26.3.json.modweft.bak

== verify ==
exit=0
检查版本: 26.3
  [OK]   配置 JSON  43707 B
  [OK]   agent jar  2907588 B
  [OK]   stubs jar  8463 B
  [OK]   -javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\mods-modweft-test
检查通过。

== uninstall ==
exit=0
已从原版配置 26.3 移除 javaagent 与 -Dmcbridge.gameDir。
已删除 ...\mcbridge\mcbridge-agent.jar
已删除 ...\mcbridge\mcbridge-stubs.jar
已删除 ...\mcbridge\install.json
after: jvmCount=17 agentEntries=0 gameDirEntries=0

== verify after uninstall ==
exit=1
检查失败: 没有安装记录，无法确定要检查哪个版本。

== reinstall (leave installed) ==
exit=0
```

### 启动验证

直接用修改后的原版 `26.3` 启动，没有额外传 `-javaagent`：

```powershell
python crossloader.py launch 26.3 --game-dir E:\Minecraft\.minecraft --username Direct26 --java E:\java26\bin\java.exe
```

日志（`docs/evidence/installer-launch-v017.txt`）：

```text
[agent] injected Minecraft.<init> @578 (before debugEntries)
[agent] injected TitleScreen.init TAIL
[splash] drawing ModWeft wordmark in vanilla loading overlay 427x240
[splash] title screen ready
[splash] title screen first frame
```

截图 `docs/evidence/installer-direct-263.png`：854×480，23,828 B，SHA256 `65C0527A655556885D9282D05E100E6D69CC2F17051B33804CDA912153506736`；红色 Mojang 加载页中央显示 `ModWeft` 字标（淡出中），证明 agent 已从原版配置加载。

### 安装器界面

- `docs/evidence/installer-ui-v017.png`：760×650，28,328 B，SHA256 `86500CC8072972644CFD0210B9692495814D4E31BA07D2A84FD9E3C1F812A808`
- `docs/evidence/installer-ui-v017-verify.png`：760×650，32,369 B，SHA256 `4995AFBB61C2B0ED290AB3A59181D037E2A528E49D39BF308E4C9835379E177C`
- GUI 已去掉“新配置名”，右侧写明“直接修改原版 / 安装前自动备份 JSON / 不新增版本配置”；“检查安装”通过 GUI 实际点击，日志显示 `[OK]`
- 版本默认 `26.3`，安装后模组目录从 manifest 回填为 `mods-modweft-test`

### 发布

- Release：`https://github.com/NVP12100F/modweft/releases/tag/v0.1.7`，release id `470898575`，prerelease
- 资产：`ModWeftInstaller.exe` 2,944,000 B / asset id `839480247`；`mcbridge-agent.jar` 2,907,588 B / asset id `839480583`；`mcbridge-stubs.jar` 8,463 B / asset id `839480841`
- 匿名下载核对：三个资产的 API asset 端点均返回 HTTP 200，下载大小与 SHA256 与本地逐位一致
- 用匿名下载的 `ModWeftInstaller.exe` 直接执行 `--cli --verify --game-dir E:\Minecraft\.minecraft --version 26.3`，退出码 0，日志显示 `[OK]`

---

## v0.1.6 — Windows 单文件安装器（2026-12-06）

这一版交付 `ModWeftInstaller.exe`：WinForms GUI + `--cli`，agent/stubs 作为嵌入资源打进 exe；安装时只新建 `<版本>-modweft` 配置，不改原版配置。

### 被测产物

| 附件 | 大小 | SHA256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 2,944,000 B | `CC115F5DF535BC3099D93ED5E32571EAFA41462794AAEB50F9C1A40A2D8329E9` |
| `mcbridge-agent.jar`（嵌入 exe） | 2,907,588 B | `153D10475D9FFEE863902A56EDFD1596B121EA1B67DE25583C11353EE483649F` |
| `mcbridge-stubs.jar`（嵌入 exe） | 8,463 B | `EF1B4B757989A3D281D162F9565FCA3A72FCA9EDB885A997866F3D95DAF9D66A` |

- 构建：`pwsh -NoProfile -File .\installer\build.ps1 -SkipAgentBuild`（.NET Framework 4.x `csc.exe`，不需要 `dotnet`）
- 对应标签：`v0.1.6`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 安装目标：`E:\Minecraft\.minecraft`
- 基础版本：`26.3`；新配置：`26.3-modweft-installer`；模组目录：`E:\Minecraft\.minecraft\mods-modweft-test`

### 安装结果

- 配置 JSON：`versions\26.3-modweft-installer\26.3-modweft-installer.json`，43,737 B，SHA256 `2AB941E1CB1AF426DA5E5CA68F6E17918FE53749C4348AAD440AE459435CBC11`
- 配置 jar：`versions\26.3-modweft-installer\26.3-modweft-installer.jar`，41,483,720 B（从 `26.3\26.3.jar` 复制）
- `arguments.jvm` 19 项，最后一项为：
  `-javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\mods-modweft-test`
- `mcbridge\install.json` 记录 `profileId`、`sourceVersion`、`gameDir`、`modsDir`、agent/stubs 路径和安装时间
- 原版 `versions\26.3\26.3.json` 的 mtime 仍为 `2026-12-03 22:23:20`，本次安装没有写入它；安装器只读取它作为模板

### 安装 / 检查 / 卸载

`docs/evidence/installer-cli-v016.txt` 保存了完整控制台记录，关键结果：

```text
== install ==
exit=0
安装完成。
  配置名  : 26.3-modweft-installer
  基础版本: 26.3
  游戏目录: E:\Minecraft\.minecraft
  模组目录: E:\Minecraft\.minecraft\mods-modweft-test

== verify ==
exit=0
检查配置: 26.3-modweft-installer
  [OK]   配置 JSON  43737 B
  [OK]   agent jar  2907588 B
  [OK]   stubs jar  8463 B
  [OK]   -javaagent:E:\Minecraft\.minecraft\mcbridge\mcbridge-agent.jar=E:\Minecraft\.minecraft\mods-modweft-test
检查通过。

== uninstall ==
exit=0
已从配置 26.3-modweft-installer 移除 -javaagent。
已删除 ...\mcbridge\mcbridge-agent.jar
已删除 ...\mcbridge\mcbridge-stubs.jar
已删除 ...\mcbridge\install.json
after.uninstall: jvmCount=18 agentEntries=0 agentFile=False

== reinstall (leave installed) ==
exit=0
```

### 启动验证

用安装器创建的配置启动，没有额外传 `-javaagent`：

```powershell
python crossloader.py launch 26.3-modweft-installer --game-dir E:\Minecraft\.minecraft --username Installed --java E:\java26\bin\java.exe
```

日志：

```text
[agent] loaded, args=E:\Minecraft\.minecraft\mods-modweft-test
[11:16:34] [Render thread/INFO]: [STDOUT]: [splash] drawing ModWeft wordmark in vanilla loading overlay 427x240
[11:16:36] [Render thread/INFO]: [STDOUT]: [splash] title screen ready
[11:16:37] [Render thread/INFO]: [STDOUT]: [splash] title screen first frame
```

截图 `docs/evidence/installer-launch-wordmark.png`：854×480，23,828 B，SHA256 `AE813877C662E0053DF6BACDA1D0171D958768F57FA7449F580BFFAEEEEF2057`；红色 Mojang 加载页中央显示白色 `ModWeft`。

### 安装器界面

`docs/evidence/installer-ui.png`：760×650，31,328 B，SHA256 `90A049D717A9A862C89739CCE7E875A19279F6B33D56CEBBB502B4AC52324DAF`。截图里的“检查安装”已经通过 GUI 实际点击，日志框显示 `[OK]`。

- GUI 字段：游戏目录、版本、模组目录、新配置名
- 按钮：安装、检查安装、卸载、打开版本目录
- 默认游戏目录会读 `MCBRIDGE_MC_DIR`，否则探测 `%APPDATA%\.minecraft` / `E:\Minecraft\.minecraft` 等常见路径
- `docs/evidence/installer-cli-v016.txt` SHA256 `164A93243D37ACAF27320DC123E314AE89BEDFC4A2DE42B177DCF8C163614EE8`
- `docs/evidence/installer-launch-v016.txt` SHA256 `DB7976CAECB4A8446B9D7FDEF43D8A2913D30408C7A0BB5B1CA0F6CEC0E94BA8`

### 发布

- Release：`https://github.com/NVP12100F/modweft/releases/tag/v0.1.6`，release id `470863374`，prerelease
- 资产：`ModWeftInstaller.exe` 2,944,000 B / asset id `839298651`；`mcbridge-agent.jar` 2,907,588 B / asset id `839298868`；`mcbridge-stubs.jar` 8,463 B / asset id `839299091`
- 匿名下载核对：三个资产的 API asset 端点下载大小与 SHA256 均与本地逐位一致

---

## v0.1.5 — 原版加载画面内嵌 ModWeft 字标（2026-12-05）

这一版不再另开 Swing 窗口，而是在 Minecraft 自己的 `LoadingOverlay` 上用 Mixin 叠加 `ModWeft` 字标。字模直接取自原版 `assets/minecraft/textures/font/ascii.png`，所以字形与游戏内字体一致；白字、居中、无边框，跟随原版加载页一起淡出。

### 被测产物

| 附件 | 大小 | 类数 | SHA256 |
|---|---:|---:|---|
| `mcbridge-agent.jar` | 2,907,588 B | 161 + 7 个依赖 jar | `153D10475D9FFEE863902A56EDFD1596B121EA1B67DE25583C11353EE483649F` |
| `mcbridge-stubs.jar` | 8,463 B | 14 | `EF1B4B757989A3D281D162F9565FCA3A72FCA9EDB885A997866F3D95DAF9D66A` |

- 构建：`pwsh -NoProfile -File .\build.ps1`
- 对应标签：`v0.1.5`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 测试实例：`26.3-modweft-test`；mods：`hello-1.0.0.jar`、`mixinmod-0.2.0.jar`、`standard-1.0.0.jar`
- 启动方式：`crossloader.py launch ... -javaagent:mcbridge-agent.jar=<mods>`，无额外 `-D` 开关

### 实现要点

1. `LoadingOverlayMixin` 用真实 SpongePowered Mixin 注入 `LoadingOverlay.<init>` TAIL 和 `extractRenderState` TAIL；不再手改 `LoadingOverlay` 的 StackMapTable，避免加载页整块黑屏。
2. 原版在资源重载前没有可用 `Font`，直接 `text()` 会把每个字符画成缺字方块（见 `vanilla-loading-2-crop.png`）。因此从游戏 jar 提取 `ascii.png` 的 8×8 字模，按 6px 步进预生成 42×9 的 `ModWeft` 字标。
3. 运行时注册 `modweft:early_wordmark` 动态纹理，走 `GuiGraphicsExtractor.blit` 绘制，2 倍放大为 84×18，`x=(guiWidth-84)/2`、`y=guiHeight*0.72-9`；关闭线性过滤保持像素边缘。
4. 读取 `LoadingOverlay.fadeOutStart`，按 1 秒淡出计算 alpha，字标随原版加载页一起消失。
5. `-Dmcbridge.splash=true` 仍可启用旧的 Swing 调试页；默认 `false`，正常启动只走原版 overlay。

### 实测日志

```text
[mixin] apply modweft_agent.mixins.json:LoadingOverlayMixin from mod (unknown) from net.minecraft.client.gui.screens.LoadingOverlay
[splash] drawing ModWeft wordmark in vanilla loading overlay 427x240
[splash] title screen ready
[splash] title screen first frame
```

### 截图

- `docs/evidence/vanilla-overlay-final.png` — 原版红色 Mojang 加载页，`ModWeft` 字标居中显示，Mojang 标志与进度条保持原样；F2 落盘，854×480，23,828 B，SHA256 `958C51427FF607DD6623930349F1B320AF1AAF79E66CEBE0CF70F37FBA4691BE`。
- `docs/evidence/vanilla-overlay-wordmark-zoom.png` — 同一帧的局部 2 倍放大，检查字形与像素边缘。
- `docs/evidence/vanilla-overlay-v015.txt` — 本次运行的 Mixin 命中与字标绘制日志（SHA256 `27F57AADDCA9CB786EA1E457FCEC566187B2E5542C850A1F4AACC882B3459A0F`）。

---

## v0.1.4 — Forge 风格早期加载页（2026-12-05）

这一版在 `premain` 阶段拉起一个独立的 Swing `JWindow`，在 Minecraft 主窗口出现之前显示 ModWeft 品牌、启动阶段、百分比进度、模组数量、堆内存和最近加载日志。标题界面（`TitleScreen.init`）构造完成后自动退场；直接 quick-play 进世界时轮询 `Minecraft.level != null` 退场。

### 被测产物

| 附件 | 大小 | 类数 | SHA256 |
|---|---:|---:|---|
| `mcbridge-agent.jar` | 2,901,329 B | 158 + 7 个依赖 jar | `CA2E3023D9063F72856EEEA2F26F57A15968D25B3F0100FECBD7E478E808DC8E` |
| `mcbridge-stubs.jar` | 8,463 B | 14 | `1E8E31879A8442CDEAFF87880212CDDE3463C895DE4D5CDC0BF8FE3A1660FC4F` |

- 构建：`pwsh -NoProfile -File .\build.ps1 -SkipDeploy`
- 对应标签：`v0.1.4`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 测试实例：`26.3-modweft-test`；mods：`hello-1.0.0.jar`、`mixinmod-0.2.0.jar`、`standard-1.0.0.jar`
- 启动方式：`crossloader.py launch ... -javaagent:mcbridge-agent.jar=<mods>`；证据运行额外加了 `-Dmcbridge.splash.hold=15000`（标题就绪后停留 15 秒，便于截图），正式默认是 1200 ms。

### 实测日志

```text
[splash] shown 760x460
[loader] scanned 3 jar(s), 3 mod(s), 0 problem(s)
[agent] mixin backend = real
[injected] agent:title-init
[splash] title screen ready
[21:30:35] [ModWeft-Splash-Close/INFO]: [STDOUT]: [splash] closed
```

直接 quick-play `bridge-sodium-world` 的最终产物运行：

```text
[splash] shown 760x460
[21:33:22] [ModWeft-Splash-Close/INFO]: [STDOUT]: [splash] closed
进程主窗口标题：Minecraft 26.3 - 单人游戏
```

完整 stdout（300,367 B）：`docs/evidence/splash-v014-stdout.txt`；stderr 为空：`docs/evidence/splash-v014-stderr.txt`。quick-play 世界运行单独留档：`docs/evidence/splash-v014-world-stdout.txt`（343,686 B）、`docs/evidence/splash-v014-world-stderr.txt`。

### 截图

- 52%：`docs/evidence/splash-final-6s.png`（阶段 `Waiting for Minecraft`，3 mods 已扫描）
- 100%：`docs/evidence/splash-ready-v014-final.png`（`READY`、`100%`、内存与日志）
- 退场后标题界面：`docs/evidence/splash-title-v014-final.png`
- 退场后真实世界：`docs/evidence/splash-world-v014-final.png`（`Minecraft 26.3 - 单人游戏`，Sodium 世界，HUD 与快捷栏）

### Release 资产复测

从 `v0.1.4` Release 匿名下载两个资产，SHA256 与本地构建逐位一致；再用下载到临时目录的 `mcbridge-agent.jar`（旁边放同目录的 `mcbridge-stubs.jar`）直接启动 `bridge-sodium-world`：

```text
[agent] loaded, args=E:\Minecraft\.minecraft\mods-modweft-test
[splash] shown 760x460
[21:36:40] [ModWeft-Splash-Close/INFO]: [STDOUT]: [splash] closed
进程主窗口标题：Minecraft 26.3 - 单人游戏
```

截图：`docs/evidence/release-v014-world.png`；完整 stdout：`docs/evidence/release-v014-stdout.txt`（339,406 B），stderr 为空：`docs/evidence/release-v014-stderr.txt`。

### 行为与开关

- `-Dmcbridge.splash=0`：完全关闭加载页。
- `-Dmcbridge.splash.hold=<ms>`：标题/世界就绪后的停留时间，默认 1200。
- 加载页不依赖 GLFW 或 Minecraft 类；AWT 不可用（headless / 初始化失败）时只打印 `[splash] unavailable`，不阻断启动。
- 退场条件：`TitleScreen.init` 尾部标记，或 `Minecraft.level != null`；90 秒兜底。

---

## v0.1.3 — 真实 SpongePowered Mixin + MixinExtras（2026-12-05）

这一版把自研 Mixin 子集换成了**真实的 SpongePowered Mixin 0.8.7**。Mixin 不再由 ModWeft 自己解析注解、拼字节码，而是作为第二级 `ClassFileTransformer` 接入 JVM；`IMixinService` 负责把 Mixin 的配置、处理类、目标类字节码接回 per-mod `URLClassLoader`。

### 被测产物

| 附件 | 大小 | 类数 | SHA256 |
|---|---:|---:|---|
| `mcbridge-agent.jar` | 2,890,906 B | 156 + 7 个依赖 jar | `F474F16C7634E85695450D7CF55CC1FCA220862020E6BF5838EE4E4BCC205B35` |
| `mcbridge-stubs.jar` | 8,463 B | 14 | `2C97F4DBFB438CE4597B30C590310FE700D6E126B85F6A195FAF821E9AEF8B1F` |

- 构建：`pwsh -NoProfile -File .\build.ps1 -SkipDeploy`
- 对应标签：`v0.1.3`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 后端版本：SpongePowered Mixin 0.8.7（`sponge-mixin 0.17.5+mixin.0.8.7`）、ASM 9.10.1、MixinExtras 0.5.4

### 改了什么

1. **真实 Mixin 初始化**：`MixinBridge.prepare()` 设置 `mixin.service` / `mixin.env.side=CLIENT`，调用 `MixinBootstrap.init()`，创建 `ModWeftMixinService` 的 transformer 并 `setActiveTransformer`，再初始化 MixinExtras，最后 `gotoPhase(DEFAULT)`。
2. **自定义 MixinService**：实现 `IClassProvider`、`IClassBytecodeProvider`、`IClassTracker`、`ITransformerProvider`、`IMixinAuditTrail`。`findClass` / `getClassNode` 优先走 ModWeft 的 per-mod loader；`getClassRestrictions()` 返回空串，避免 Mixin 把合法包名当受限包。
3. **全局属性服务**：Mixin 自带的 `Blackboard` 依赖 LaunchWrapper / ModLauncher，ModWeft 都没有。新增 `ModWeftGlobalPropertyService` 并在 agent 的 `META-INF/services` 中注册，真实 Mixin 才不再退到 `legacy/fallback`。
4. **ASM 版本探测**：Mixin 0.8.7 会把合并后的 ASM 误判成 9.0，从而拒绝 `JAVA_21`。`pack_agent.py` 在 manifest 写入 `org/objectweb/asm/` 包级 `Implementation-Version: 9.10.1` 后解决。
5. **CallbackInfo 构造器**：真实 Mixin 的 `CallbackInfo` 构造器是 `(String, boolean)`，旧硬编码注入生成的 `new CallbackInfo()` 会 `NoSuchMethodError`。改为统一走 `Hook.newCallbackInfo*` 工厂，避免栈帧顺序错误。
6. **MixinExtras 注解兼容**：Mixin 0.8.7 的 `@Redirect.at()` / `@ModifyArg.at()` 是数组，ASM 把单元素数组读成 `List`，MixinExtras 0.5.4 的 `FactoryRedirectWrapperMixinTransformer` 仍按单个 `AnnotationNode` 读取，抛 `ClassCastException: ArrayList cannot be cast to AnnotationNode`。新增 `MixinAnnotationCompatExtension`，在 MixinExtras 的 preApply 之前把单元素数组折叠成单值；Mixin 自己读取时会再包回 List。
7. **合成类定义**：`@ModifyArgs` 会生成 `org.spongepowered.asm.synthetic.args.Args$N`。JVM 不会为“找不到字节码”的类调用 transformer，所以 `MixinBridge` 在目标类转换后扫描它引用的 synthetic 类，调用活动 transformer 的 `generateClass`，再用同包锚点 `SyntheticAnchor` 定义到 app loader。

### 语义实测矩阵

测试 mod：`mixinmod-0.2.0.jar`，目标类 `ProbeTarget` / `AdvancedTarget`，真实 Minecraft 目标 `Minecraft` / `TitleScreen` / `ServerPlayerGameMode`。

| 语义 | 实测日志 |
|---|---|
| `@Inject` HEAD/TAIL/RETURN/INVOKE/FIELD | `probe target after bump = 101`、`shadow read at RETURN = 101`、`@Inject before read() call` |
| `@Inject(cancellable=true)` + `ci.cancel()` | `probe target cancelable = 0`、`value after cancel = 101` |
| `CallbackInfoReturnable.cancel()` / `setReturnValue` | `returnable = 777`、`returnableString = bridge`、`returnableBool = false` |
| `@Redirect` 方法/静态/字段 | `composed = 42`、`sum = 99`、`staticSum = 77`、`rawValue = 555` |
| `@ModifyArg` 实例/静态 | `adjusted = 17`、`staticAdjusted = 120` |
| `@Shadow` 字段/实例方法/静态方法 | `read at HEAD = 7`、`plain = 7`、`plainAdd(4) = 5`、`plainStatic = 11` |
| 构造器 `@Inject(<init>, TAIL)` | `advanced after ctor = 1005` |
| `@Overwrite` | `advanced overwritten = 99` |
| `@ModifyConstant(intValue=5)` | `advanced constantUser = 1055` |
| `@ModifyVariable(index=2)` | `advanced localUser(4) = 14` |
| `@ModifyArgs` | `advanced maxUser = 200` |
| `@Accessor` get/set | `getSecret = 7`、`setSecret -> 42` |
| `@Invoker` | `hidden(4) = 12` |
| MixinExtras `@WrapOperation` | `min(8,3) = 3`、`advanced minUser = 30` |

### 真实游戏链路

```text
[mixin] MixinExtras initialized
[mixin] real SpongePowered Mixin active, version=0.8.7, compatibility=JAVA_17
[mixin] apply mixinmod.mixins.json:RunMixin from ... from net.minecraft.client.Minecraft
[mixinmod] real @Mixin fired: Minecraft#run HEAD (descriptor form)
[mixinmod] real @Mixin fired: Minecraft#run HEAD (name-only form)
[mixinmod] real @Mixin fired: Minecraft#run HEAD (CallbackInfo form)
[mixin] apply mixinmod.mixins.json:TitleMixin from ... from net.minecraft.client.gui.screens.TitleScreen
[mixinmod] real @Mixin fired: TitleScreen#init HEAD (name-only lookup)
[mixinmod] real @Mixin fired: TitleScreen#init TAIL
[mixin] apply mixinmod.mixins.json:FabricEventMixin from ... from net.minecraft.server.level.ServerPlayerGameMode
MixinTest[local:E:50fddc86] logged in with entity id 1 at (3.5, 4.0, -2.5)
```

无 `ClassCastException`、无 `MixinTransformerError`、无 `InjectionError`。

- 截图：`docs/evidence/mixin-real-world-v013.png`（235,995 B，F2 落盘）
- 完整 stdout：`docs/evidence/mixin-real-stdout-v013.txt`（320,571 B）
- 摘要：`docs/evidence/mixin-real-v013.txt`

### 保留的回退开关

- `-Dmcbridge.mixin=legacy`：回到旧自研注入路径。
- `-Dmcbridge.mixinextras=0`：关闭 MixinExtras 初始化；核心 Mixin 仍工作。

---

## v0.1.2 — 纯客户端 Fabric 模组与 CLIENT_STARTED（2026-12-03）

这一轮修的是 Fabric 客户端模组的初始化链：Sodium 这类**只有 `client` 入口、没有 `main`** 的模组此前既不会被执行顺序收录，也收不到 `fabric-api` 的 `ClientLifecycleEvents.CLIENT_STARTED`，结果主菜单正常、进世界必崩。

### 被测产物

| 附件 | 大小 | 类数 | SHA256 |
|---|---:|---:|---|
| `mcbridge-agent.jar` | 230,621 B | 140 | `C1F2CC2C1DB24D495C38C3DC93E0135BC85EA897E463AF483913940A3B9F8C05` |
| `mcbridge-stubs.jar` | 14,630 B | 25 | `B0E873B420E13450DF540A20D166D79A0D220AA4CEFFC7C47A5803E42CCE0F91` |

- 对应提交：`699ddce523caac4aab084c43c26afce933e8b021`
- 构建：`pwsh -NoProfile -File .\build.ps1 -SkipDeploy`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3

### 改了什么

1. `ModLoader.order()` 现在会把 `CLIENT_ENTRIES` 里的纯客户端模组一并纳入执行顺序。之前只遍历 `ENTRIES`（有 `main` 入口的模组），Sodium 的 `onInitializeClient` 从来没有被执行。
2. 客户端入口全部跑完后，手动派发一次 `net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED`。ModWeft 不执行 `fabric-api` 各模块的初始化，也没有它的客户端生命周期 mixin，这个事件不会自己触发；Sodium 的配置和渲染器就挂在它上面。

### 回归结果

| 场景 | 结果 | 说明 |
|---|---|---|
| Fabric 10 Mod（known10） | **10/10 PASS** | 每个都进世界 + 截图，无崩溃；摘要 `docs/evidence/known10-summary-v012.json` |
| Forge 冒烟（GeckoLib / Cherished Worlds） | **2/2 PASS** | Cherished Worlds 首跑因 `out/jars/libs` 缺失 FAIL，补 `libs` 后 PASS；摘要 `docs/evidence/forge-smoke-summary.json` |
| NeoForge 冒烟（AppleSkin / Cloth Config） | **2/2 PASS** | 摘要 `docs/evidence/neoforge-smoke-summary.json` |
| 三加载器混加 9 Mod（mixed3） | **9/9 PASS** | World=True、Screenshot=True、重复类 0；摘要 `docs/evidence/mixed3-summary-v012.json` |
| 进世界基线（verify-world） | **87 项通过 / 0 失败** | 含 2 张截图落盘 |

### Sodium Fabric 实测（PCL 实例）

实例：`E:\Minecraft\.minecraft\versions\26.3`，`mods` 里是 `sodium-fabric-0.9.4-beta.2+mc26.3.jar` + `fabric-api-0.167.0+26.3.jar`，版本 JSON 带 `-javaagent`、`-Dmcbridge.gameDir` 和两条 `-XX:CompileCommand`。

```
[loader] starting 2 client entrypoint set(s)
[loader] all client entrypoints started
[loader] fabric CLIENT_STARTED dispatched
[hello] world loaded -> Bridge Test (IntegratedServer)
[loader] Sodium renderer.reload() done on SodiumWorldRenderer level=ClientLevel
[hello] showcase taking screenshot
```

修复前同一套配置的失败链：`Sodium mod config not found` → `Config not yet available` → 进世界 `NullPointerException: ... uniformBufferManager is null`。现在 Sodium 的区块渲染器真正接管，进世界、行走、截图均正常。

- 截图：`docs/evidence/sodium-world.png`（204,396 B，F2 落盘）
- 过滤后的运行日志：`docs/evidence/sodium-run.txt`
- 启动器输出：`docs/evidence/sodium-stdout.txt`

Iris 仍是不可用状态，见 `docs/COMPATIBILITY.md` 的「客户端渲染模组」。

---

# 发布证据：v0.1.1（历史）

这一页记录 **v0.1.1 发布产物本身**跑出来的结果，不是开发树里的旧结论。所有启动都是真实 Minecraft 26.3 进程，串行执行，同一时间只有一个实例。

## 被测产物

| 附件 | 大小 | 类数 | SHA256 |
|---|---:|---:|---|
| `mcbridge-agent.jar` | 230,051 B | 140 | `82C8A04E1D8E829C2344C8BDB49D70747BAC6085339D4638DD9DAC75D541B49E` |
| `mcbridge-stubs.jar` | 14,630 B | 25 | `C1192159E99E09128266C9AA9FA5C12490FB4E2F2EE70EDDA2717EE7BFE987D0` |

- 对应提交：`9ffb1be995749c77ca0a2e6af8cb8cea3fe47632`
- 构建：`pwsh -NoProfile -File .\build.ps1 -SkipDeploy`
- 环境：Windows 11 10.0 amd64，JDK 26.0.2.1，Minecraft 26.3
- 资产校验：从 Release 匿名下载两个附件，SHA256 与本地构建逐位一致。

## 兼容性矩阵

| 场景 | 结果 | 说明 |
|---|---|---|
| Fabric 10 Mod（known10） | **10/10 PASS** | 每个 Mod 单独启动，进世界 + 截图 |
| Forge 10 Mod（forge10） | **10/10 PASS** | 同上，`Ctor=True` |
| NeoForge 10 Mod（neoforge10） | **10/10 PASS** | 同上，`Ctor=True` |
| 三加载器混加 9 Mod（mixed3） | **9/9 PASS** | 同进程、`platform=auto`，`World=True`、`Screenshot=True`、重复类 0 |
| 暮色森林 4.8.4216（twilight） | **PASS** | 进 TF 维度、客户端读回、截图；前进传送门旅行 + 返回门生成 |
| 主基线/进世界断言（verify-world） | **87 项通过 / 0 失败** | 含 2 张截图落盘（164,744 B / 86,308 B） |

原始摘要：`docs/evidence/known10-summary.json`、`forge10-summary.json`、`neoforge10-summary.json`、`mixed3-summary.json`、`twilight-summary.json`。

暮色这一轮的传送门日志：

```
[tf] portal create=true blocks=4 base=BlockPos{x=-63, y=68, z=90} sample=Block{twilightforest:twilight_portal}
[tf] portal destination -> twilightforest:twilight_forest @ (-501.5, 32.0, 724.5)
[tf] portal travel -> player dim twilightforest:twilight_forest pos BlockPos{x=-502, y=32, z=724}
[tf] portal create=true blocks=4 base=BlockPos{x=-5, y=-17, z=4} ...
[tf] portal destination -> minecraft:overworld @ (-63.5, 69.0, 91.5)
[hello] client readback ... | client dim twilightforest:twilight_forest
[hello] showcase taking screenshot
```

**说明**：这一轮记录到的是“前进传送门真的旅行 + 返回门生成并算出目的地”，没有记录到返回旅行本身（测试脚本在截图后 20 秒就收尾）。之前文档里的“双向”来自更早的手工验证，这页只写这一轮能看到的东西。

## 诊断专项

用一个故意引用不存在桩的 Mod（`BrokenMod extends net.fabricmc.api.DoesNotExist`）启动发布 jar，标准输出第一现场：

```
[agent][missing] net/fabricmc/api/DoesNotExist  <- com/example/BrokenMod (mods-broken/brokenmod-1.0.0.jar)  [not on classpath; add a stub or ship the dependency]
[loader] entrypoint failed: brokenmod -> com.example.BrokenMod.onInitialize: java.lang.ClassNotFoundException: net.fabricmc.api.DoesNotExist
```

完整片段：`docs/evidence/broken-mod-stdout.txt`。

`-Dmcbridge.diagnose=1` 的报告样张：`docs/evidence/modweft-diagnose-7mods.txt`（7 个测试 Mod、三加载器混装）：

```
classes   : 12651 seen, 17 patched, 5945 bytes net change
[fabric] hello / mixinmod / nestedmod / standard
[forge] forgeish / forgenested
[neoforge] neoforgeish
8 target class(es), 27 hook(s), 3 redirect site(s), 2 modifyarg site(s)
problems: 0
missing classes:  (none)
```

## v0.1.9：ModMenu 真正打开（2026-12-06）

16:48 的 `TitleScreen -> ScreenExtensions` ClassCastException 已解决。关键不是只把嵌套 jar 加进 classpath，而是：

- 在扫描任何模组前，从 `fabric-api-0.167.0+26.3.jar` 的 `META-INF/jars/` 预注册 `fabric-screen-api-v1` 的 `ScreenMixin`，避免 `Screen` 被提前加载后 Mixin 报 `target was loaded too early`；
- 给 ModMenu 补 `FabricLoader.getAllMods()`、`ModContainer.getPath()`、`ModMetadata.getIconPath()` 等最小桩；
- 标题界面增加一个不依赖 `MixinTitleScreen` 的“Mods”按钮，点击打开 `com.terraformersmc.modmenu.gui.ModsScreen`，避开 TitleScreen 在 mixin 配置登记前被加载的问题。

实测（18:42，PID 5984）：

```
[loader] pre-registered ScreenMixin before Minecraft classes
[mixin] apply fabric-screen-api-v1.mixins.json:ScreenMixin ... from net.minecraft.client.gui.screens.Screen
[18:42:21] [STDOUT]: [hook] ModMenu button added to title screen
[18:42:21] [STDOUT]: [hook] ModsScreen opened
[18:42:21] [STDOUT]: [splash] title screen ready
```

- 标题界面：`docs/evidence/v019-title-modmenu-final.png`
- ModsScreen：`docs/evidence/v019-modsscreen-final.png`，显示 13 个模组
- 完整片段：`docs/evidence/v019-final-stdout.txt`
- 无新 crash report；最新仍是 `crash-2026-12-06_16.48.58-client.txt`

## v0.1.10：Iris 真正加载（2026-12-07）

Iris 此前只打印 `config registered`、从不 `apply`：`ModLoader.scan` 按 jar 顺序加载入口类，ForgeConfigAPIPort 的入口先触发了第一次 Mixin transform，`MixinProcessor` 选 `pendingConfigs` 时 Iris 的配置还没登记。v0.1.10 先在加载任何入口类之前预登记所有顶层 Fabric mixin 配置，再加载入口。

修完预登记后 Iris 大量 `apply`，但 `MixinOptions_Entrypoint` 在 `Minecraft.<init>` 对 `new Options(...)` 的 INVOKE 注入会被 Mixin 0.8.7 编成损坏常量池（`VerifyError: Illegal type at constant pool entry 4887`）。没有改 Iris jar，而是在 `openMixinResource` 里内存清洗 `mixins.iris.json`，只摘掉这一个 mixin；Iris 的早期初始化改由 `OptionsIrisEarlyMixin` 在 `Options.<init>` TAIL 补上。Iris 的 `MixinOptions_CloudsOverride` 还会生成 `Options$Anonymous$...` 合成类，`MixinBridge` 现在记录目标类引用的匿名合成类，并在 Options 构造完成时用 `privateLookupIn(...).defineClass(...)` 主动定义，避免 `NoClassDefFoundError`。

实测（原始 Iris jar，SHA256 `B05F37...`，未改 jar）：

```
[mixin] iris: skipped MixinOptions_Entrypoint (Mixin 0.8.7 ctor-INVOKE VerifyError)
[loader] pre-registered 13 top-level mixin config(s) before entrypoints
[mixin] apply mixins.iris.json:texture.MixinIdentifier ... from net.minecraft.resources.Identifier
...
[mixin] generated anonymous synthetic: net.minecraft.client.Options$Anonymous$96a1caa2358a30f3a6a35ff1c6c7dbc8 (1122 bytes)
[mixin] anonymous synthetic defined: net.minecraft.client.Options$Anonymous$96a1caa2358a30f3a6a35ff1c6c7dbc8 (1122 bytes)
[agent] Iris early init after Options.<init>
Shaders are disabled because no valid shaderpack is selected
Creating pipeline for dimension minecraft:overworld
[splash] title screen ready
[splash] title screen first frame
```

- PCL 实际启动的 PID 38588，`LatestLaunch.bat` 中 javaagent 为版本本地路径；标题界面 854×480，`latest.log` 共 136 条 `apply mixins.iris`。
- 标题界面：`docs/evidence/v0110-title-pcl.png`
- Mods 页面（19 个模组）：`docs/evidence/v0110-modsscreen-pcl.png`
- 选中 `iris`：`docs/evidence/v0110-iris-modsscreen.png`，显示 `Iris v1.12.3+mc26.3`
- 安装与路径证据：`docs/evidence/install-v0110-versionlocal.txt`
- 关键 stdout：`docs/evidence/v0110-final-stdout.txt`
- PCL 启动脚本：`docs/evidence/v0110-pcl-latestlaunch.bat`
- 无新 crash report。

## v0.1.11：主菜单版本水印（2026-12-07）

`Hook.addVersionWatermark()` 在 `TitleScreen.init` TAIL 通过 `StringWidget` 加一行运行时水印，文本由 `mcbridge.agent.Version.MODWEFT_VERSION` 生成：

```
已修改 / ModWeft v0.1.11
```

位置按当前 GUI 逻辑尺寸计算：`x = width - textWidth - 6`，`y = height - 20`；落在“退出游戏”按钮下方、版权行上方，不挡按钮。`addVersionWatermark()` 与 `addModMenuButton()` 独立，Mods 按钮已存在时仍会补水印。

PCL 实测（Minecraft 26.3，版本本地 agent，PID 16636）：

```
[20:52:07] [STDOUT]: [hook] ModWeft watermark added: 已修改 / ModWeft v0.1.11 at 303,220
[20:52:07] [STDOUT]: [hook] ModWeft watermark added: 已修改 / ModWeft v0.1.11 at 303,220
[20:52:08] [STDOUT]: [splash] title screen first frame
```

- 完整标题界面：`docs/evidence/v0111-title-watermark.png`（854×480，20:52:21）
- 右下角 2× 放大：`docs/evidence/v0111-watermark-closeup.png`
- 安装/路径/哈希/verify 输出：`docs/evidence/install-v0111-versionlocal.txt`
- 关键 stdout：`docs/evidence/v0111-watermark-stdout.txt`
- 日志出现两次 watermark 是因为 TitleScreen 在当前启动里被构造/初始化两次；截图只显示一行。
- 同一次启动里 Iris 仍在 apply `mixins.iris.*`，`Creating pipeline for dimension minecraft:overworld` 正常。

## 复现

```powershell
pwsh -NoProfile -File .\build.ps1 -SkipDeploy
pwsh -NoProfile -File .\test-known10.ps1
pwsh -NoProfile -File .\test-forge10.ps1 -Loader forge
pwsh -NoProfile -File .\test-forge10.ps1 -Loader neoforge
pwsh -NoProfile -File .\test-mixed3.ps1
pwsh -NoProfile -File .\test-twilight.ps1
pwsh -NoProfile -File .\verify-world.ps1
```

矩阵脚本用 `out\jars` 里的 agent，跑之前确保 `out\jars\libs\` 里有平台库（NightConfig 等）。仓库不分发这些第三方库；部署到 `.minecraft\mcbridge\` 时用的是该目录下的 `libs\`。

## 这一轮踩到的两个环境问题（不是代码回归）

- **cherishedworlds 首跑 FAIL**：`NoClassDefFoundError: com/electronwill/nightconfig/core/ConfigFormat`。原因是矩阵用的 `out\jars` 旁边没有 `libs\`，NightConfig 不可见；把 `.minecraft\mcbridge\libs` 复制到 `out\jars\libs` 后单跑 `cherishedworlds` 为 PASS，摘要已合并。发布包本身不含 libs，这是第三方依赖的分发边界。
- **mixed3 首跑 `Screenshot=False`**：世界加载后 60 秒内玩家没进来（`showcase skipped: player never joined`），玩家实际登录比窗口晚 1 秒。重跑一次即 `Screenshot=True`；状态判定不受影响，但视觉证据以第二次为准。

`ClassLoaderErrors` 字段会把 access widener 的 `ClassCircularityError`（`java/net/URLClassLoader`、`java/io/IOException` 等）计进去，这是已知噪声，不影响加载。

## v0.1.12：Iris 设置界面入口（2026-12-07）

问题不在 Iris Mixin，也不在 `ShaderPackScreen` 本身，而在 FabricLoader 桩的 entrypoint 查询：

- `FabricLoader.Impl.getEntrypoints` / `getEntrypointContainers` 一直直接返回空列表；
- `ModLoader.loadJar` / `registerNestedFabricModule` 只解析 `main` / `client`，Iris 的 `modmenu` 与 `sodium:config_api_user` 入口从未被记录；
- ModMenu 在 `onInitializeClient()` 调 `getEntrypointContainers("modmenu", ModMenuApi.class)`，所以拿不到 `net.irisshaders.iris.compat.modmenu.ModMenuIntegration`，自然不会注册 Iris 的配置屏幕工厂。

v0.1.12 增加 `ModLoader.EXTRA_ENTRYPOINTS`，扫描时记录 `modmenu` 与 `sodium:config_api_user` 入口；`ModLoader.entrypointObjects(key, typeName)` 按需用该 mod 自己的 `URLClassLoader` 创建实例，并临时设置线程上下文类加载器；`Bridge.entrypointObjects` 把 `{modId, version, instance}` 交给 bootstrap 侧的 `FabricLoader` 桩，桩再包装成 `EntrypointContainer`。入口实例不提前创建，避免把 Iris 的类初始化提前到客户端入口阶段。

实测（Minecraft 26.3，Iris 原始 jar 未修改，PID 49740）：

```text
[21:46:37] [loader] entrypoint iris net.irisshaders.iris.compat.sodium.config.IrisConfig ready
[21:46:37] [loader] entrypoint sodium:config_api_user -> 1 instance(s) for net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint
[21:46:37] [loader] entrypoint iris net.irisshaders.iris.compat.modmenu.ModMenuIntegration ready
[21:46:37] [loader] entrypoint modmenu -> 3 instance(s) for com.terraformersmc.modmenu.api.ModMenuApi
[21:46:44] [loader] ModWeft watermark added: 已修改 / ModWeft v0.1.12 at 303,220
[21:46:45] [splash] title screen first frame
```

界面验证（两条路径）：

- ModMenu 路径：Mods 搜索 `iris` 后显示 `1/14`；选中后 ModMenu 详情页出现右上角“配置”图标。此前没有该图标。点击后 `net.irisshaders.iris.gui.screen.ShaderPackScreen` 实例存在且窗口可交互，画面显示“光影包 / 选择”“ComplementaryReimagined_r5.10.zip”“光影：已启用”以及“打开光影包文件夹… / 光影包设置… / 取消 / 应用 / 完成”。
- Sodium 路径：`选项… → 视频设置…` 的左侧栏出现 `Iris 1.12.3` 分组，下面有“光影包”和“Settings”；点 `Settings` 后右侧显示 Iris 设置项（“光影包列表… Open”“Color Space”“最大阴影距离 32 个区块”等）。这证明 `sodium:config_api_user` 入口也被 Sodium 真正消费，而不只是返回了实例。
- 没有新增 `ShaderPackScreen` 初始化异常；`latest.log` 只保留启动阶段的 `Shaders are disabled because no valid shaderpack is selected` 提示，设置界面本身正常打开。

证据：

- 标题水印：`docs/evidence/v0112-title-watermark.png`（854×480，SHA256 `E953...D6A1`）
- ModMenu 过滤 Iris：`docs/evidence/v0112-modmenu-iris-filter.png`
- Iris 选中与配置图标：`docs/evidence/v0112-modmenu-iris-selected.png`
- Iris 光影包设置界面：`docs/evidence/v0112-iris-shaderpacks.png`
- Sodium 视频设置中的 Iris 分组：`docs/evidence/v0112-sodium-video-iris.png`
- Sodium 中的 Iris Settings：`docs/evidence/v0112-sodium-iris-settings.png`
- 安装/路径/哈希：`docs/evidence/install-v0112-versionlocal.txt`
- 完整 stdout：`docs/evidence/v0112-iris-settings-stdout.txt`

## v0.1.13：进入世界时的服务端同步崩溃（2026-12-07）

这轮不是 Iris 设置入口，也不是 Mixin 注入器本身，而是 **Fabric Networking 的目标类在配置登记前就被加载**，以及 **Access Widener 只在“无注入早退”分支里被丢掉**。

### 根因

1. `ServerGamePacketListenerImpl` 没有实现 `PacketListenerExtensions`。ForgeConfigAPIPort 的 `ConfigSync.syncPendingConfigs` 会把它 cast 成该接口，服务端 tick 直接 `ClassCastException`。
2. 只把 `fabric-networking-api-v1` 加进 `NESTED_MODULE_WHITELIST` 不够：`fabric-api` 的嵌套模块是在 `loadJar` 阶段才登记，`ServerGamePacketListenerImpl` 已经错过 transform。
3. 只加 `preRegisterNetworkingModule` 会提前触发第一次 transform，`MixinProcessor` 锁定 `pendingConfigs`，把 `fabric-key-mapping-api-v1` 的 `KeyMappingMixin` 排除，转头变成 `KeyMapping -> KeyMappingExtensions` cast 失败。
4. networking 的 access widener 会提前加载 `ClientPacketListener` / `ServerGamePacketListenerImpl`；如果 mixin 配置登记晚于 AW，目标类仍会错过。
5. `MainTransformer` 末尾有 `if (publicBytes == cur && cur == bytes) return null;`。只应用了 AW、没有注入的类，`bytes` 已被 AW 替换，但 `cur == bytes` 仍成立，于是返回 `null`，JVM 拿到原始类 —— `ChunkSectionsToRender` 的 private 构造器就是这样漏掉的。

### 修复

- 在 `scan()` 中先 `preRegisterMixinConfigs`，再 `preRegisterAccessWideners`，再 `preRegisterWhitelistedNestedModules`，最后 `preloadServerNetworkingTargets`。
- 9 个白名单嵌套模块一次性预登记，networking 放最后；networking 自己的 mixin 配置先于它的 AW 登记。
- 预加载 `ServerCommonPacketListenerImpl` / `ServerGamePacketListenerImpl` 时，日志确认目标接口已经包含 `net.fabricmc.fabric.impl.networking.PacketListenerExtensions`。
- 顶层 ForgeConfigAPIPort AW 在目标类预加载前登记，`ServerCommonPacketListenerImpl.connection` 不再 protected 访问失败。
- 修正“只有 AW 变更也返回 null”的早退条件；`mixinPatch` 返回前重新应用 AW 与构造器放宽。

### 实测

```text
[mixin] apply fabric-networking-api-v1.mixins.json:ServerGamePacketListenerImplMixin
[loader] preloaded net.minecraft.server.network.ServerGamePacketListenerImpl interfaces=[
  ... net.fabricmc.fabric.impl.networking.PacketListenerExtensions]
[agent] access widener applied 1 rule(s) to net/minecraft/client/renderer/chunk/ChunkSectionsToRender
[hook] ModWeft watermark added: 已修改 / ModWeft v0.1.13 at 303,220
[splash] title screen first frame
```

- 点击“单人游戏”进入世界，窗口标题变为 `Minecraft 26.3 - 单人游戏`，服务端持续 tick。
- `latest.log` 扫描 `ClassCastException` / `IllegalAccessError` / `PacketListenerExtensions` / `SodiumChunkSection` / `ChunkSectionsToRender.<init>`：**无命中**。
- `crash-reports` 最新仍是 22:58:34 之前的旧报告，没有 23:39 之后的新服务端崩溃。
- 仍保留非致命的 ComplementaryReimagined 警告：`Unknown variable: BIOME_ICE_CAVES`、`Requested post effect does not exist: minecraft:end_of_frame`；不影响进入世界。
- 安装/校验：`docs/evidence/install-v0113-final.txt`
- 标题水印：`docs/evidence/v0113-title.png`（854×480，SHA256 `0103...0BB3`）
- 进世界截图：`docs/evidence/v0113-world.png`（854×480，SHA256 `6AC4...9026`）
- 完整 stdout：`docs/evidence/v0113-world-stdout.txt`
- 关键断言：`docs/evidence/v0113-world-verification.txt`

### 发布资产

- `ModWeftInstaller.exe`：2,965,504 B，SHA256 `904B23226EDB6D503B93019FA6671D1F776FF7C9ACA6CE9E32A77D94AAAAF9FD`
- `mcbridge-agent.jar`：2,919,144 B，SHA256 `42141356EA41766796811EDB01771FD48A403F61D1C86EE5DE5A6FFD47E368D1`
- `mcbridge-stubs.jar`：18,642 B，SHA256 `DA5E2BD0755D062562C7780F8D886846FE01DA1E00148D148199858D5B1E32EF`

- GitHub Release：[v0.1.13](https://github.com/NVP12100F/modweft/releases/tag/v0.1.13)，id `472526213`，prerelease=true；资产 id / 大小 / SHA256 见 `docs/evidence/release-v0113.txt`。

## 真实 Fabric Loader PoC — 26.3 + Fabric API + 66 模组进世界（2026-12-08）

为验证“用真实 Fabric Loader 取代 ModWeft Fabric 桩”的路线，使用 Fabric Installer 1.1.0 安装 `fabric-loader-0.20.1-26.3`，以 `KnotClient` 直接启动，不加载 ModWeft javaagent，游戏目录指向 `E:\Minecraft\.minecraft\versions\26.3`，直接读取现有 `mods`。

### 实测

- 日志开头：`Loading Minecraft 26.3 with Fabric Loader 0.20.1`、`Loading 66 mods:`。
- 加载 Fabric API 0.167.0+26.3、Sodium 0.9.4-beta.2+mc26.3、Iris 1.12.3+mc26.3、TACZ 1.2.0+fabric.26.3.R1-hotfix、ModMenu 21.0.2、ForgeConfigAPIPort 26.3.1、placeholder-api 3.2.0+26.3。
- 标题界面正常，底部显示 66 个模组，无 ModWeft 水印（确认 agent 未加载）。
- 点击“单人游戏”进入世界，日志出现 `SuperPlayer[local:E:9aa7f964] logged in with entity id 40 at (2.5, 69.0, 6.5)`；窗口标题 `Minecraft* 26.3 - 单人游戏`。
- TACZ 正常同步：212 个工作台配方、203 个 tacz 命名空间条目、16 个管线预编译完成；右上角弹药 HUD 正常。
- `crash-reports` 没有 21:26 之后的新报告；进入世界后日志无 `ERROR` / `FATAL` / `Exception`。
- 非致命：TACZ ModMenuApi NPE、离线账号 401/Realms、Iris `BIOME_ICE_CAVES` 与 `end_of_frame` 警告、Sodium AMD workaround、TACZ 方块 ID `stone_slab variant` 警告。

### 证据

- 标题界面：`docs/evidence/fabric-poc-title.png`（629,146 B，SHA256 `B552CF4ECD082C7817ABEF0E07847B739692B9FE9B513AAEAA81A4E4FE30EC27`）
- 进世界：`docs/evidence/fabric-poc-world.png`（945,205 B，SHA256 `7504B46AEAD81E21D3E0317F7CD489BA9FD10A3006D3CA55E9B49F32623D2F55`）
- 完整 stdout：`docs/evidence/fabric-poc-launch.log`（32,135 B，SHA256 `FD460FE088C432554A54CD928E0308988345EFFB8C55BDE2040FF8B68C7259C4`）
- 详细记录：`fabric-poc/RESULT.md`

### 产品化待办

- Fabric 配置 `inheritsFrom: 26.3` 会继承 `-javaagent`；正常启动器启动 Fabric 配置前，需要换成不含 ASM/Mixin 的独立最小 agent，不能只靠 `Agent.premain` 检测 `KnotClient` 后 return。原因：JVM 会把 `-javaagent` jar 追加到 system classpath，Fabric 的 `LoaderUtil.verifyClasspath` 仍会扫描到 shaded ASM。
- 安装器需要负责 Fabric Loader 库、版本 JSON 与启动参数，不能只依赖手工 `launch-fabric.ps1`。

## Fabric Phase 0 — 最小 bootstrap agent 与 Fabric Loader 共存（2026-12-08）

### 问题

完整 `mcbridge-agent.jar` 直接作为 Fabric 的 `-javaagent` 时，即使 `Agent.premain` 在检测到 `KnotClient` 后立即 return，Fabric 仍在 `Knot.<clinit>` 报：

```text
java.lang.IllegalStateException: duplicate ASM classes found on classpath:
  jar:file:/E:/Minecraft/.minecraft/libraries/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar!/org/objectweb/asm/ClassReader.class,
  jar:file:/C:/Users/.../modweft/out/jars/mcbridge-agent.jar!/org/objectweb/asm/ClassReader.class
```

原因不是 premain 继续注入，而是 JVM 把 `-javaagent` jar 追加到了 system classpath，Fabric 的 `LoaderUtil.verifyClasspath` 会扫描它。

### 方案

新增 `src/fabricbootstrap/mcbridge/fabricbootstrap/FabricBootstrapAgent.java`，构建出 `out/jars/mcbridge-fabric-bootstrap.jar`：

- 只有 `mcbridge/fabricbootstrap/FabricBootstrapAgent.class`
- 没有 ASM、Mixin、Fabric stub
- `Premain-Class: mcbridge.fabricbootstrap.FabricBootstrapAgent`
- 1,508 B，SHA256 `09990AC1B25573399EE8308989584BCD13D07A21B8AAAC44CA33890FB2136988`
- `build.ps1` 新增 `fabricbootstrap` 模块，部署时同步到 `E:\Minecraft\.minecraft\mcbridge\mcbridge-fabric-bootstrap.jar`

### 实测

启动命令：

```powershell
& 'C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\fabric-poc\launch-fabric.ps1' `
  -WithAgent `
  -AgentJar 'C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\out\jars\mcbridge-fabric-bootstrap.jar'
```

结果：

- `[fabric-bootstrap] premain, main=net.fabricmc.loader.impl.launch.knot.KnotClient, args=E:\Minecraft\.minecraft\versions\26.3\mods`
- `Loading Minecraft 26.3 with Fabric Loader 0.20.1`
- `Loading 66 mods:`
- `SuperPlayer[local:E:f0193232] logged in with entity id 50 at (2.5, 69.0, 6.5)`
- 没有 duplicate ASM，没有 `LoaderUtil.verifyClasspath` 报错
- 标题界面显示 `Minecraft 26.3（66 个模组）`，进入单人世界正常渲染

### 证据

- 标题：`docs/evidence/fabric-phase0-title.png`（544,995 B，SHA256 `5A5E55CBBF4E936BA5D129B19610B8F9FBCD5857B6A4089F9C773AB938E5282A`）
- 世界：`docs/evidence/fabric-phase0-world.png`（973,435 B，SHA256 `791B0C48CFF811E1407C09D426FB88ED8EBC0A17EECD79B2AEF40D122B8E906F`）
- 日志：`docs/evidence/fabric-phase0-launch.log`（31,112 B，SHA256 `A749DB63738E13993E930D64DA8666B6E4724E27FCB3D2CF3F88C7812840A02B`）
- 断言：`docs/evidence/fabric-phase0-verification.txt`
- 详细记录：`fabric-poc/RESULT.md` 的“Phase 0”章节

### 对 meta-loader 架构的约束

- `-javaagent` 只能承载无依赖的 bootstrap；guest transformer / FabricAdapter 必须从独立 jar + 独立 classloader 挂入。
- 完整 ModWeft agent 仍用于 ModWeft host（原版 / NeoForge 方向），不能复用为 Fabric 的 `-javaagent`。
- 这验证了 neutral host 路线的一个前提：Fabric 的 classpath 校验必须先被满足，之后才能谈 `FabricAdapter` 复用 `FabricLoaderImpl`。

## Fabric Phase 0.5 — guest transformer 隔离（2026-12-08）

### 实现

- `src/fabricguest/mcbridge/fabricguest/FabricGuestTransformer.java`：实现 `ClassFileTransformer`，用 ASM `ClassReader` 读取 `net.minecraft.*` 类名。
- `mcbridge-fabric-bootstrap.jar` 仅含 `FabricBootstrapAgent`，无 ASM/Mixin/stub。
- `mcbridge-fabric-guest.jar` 包含 guest transformer + `org/objectweb/asm/*`。
- bootstrap 从自己所在目录找 guest jar，用 `URLClassLoader(parent=platform)` 加载，再 `Instrumentation.addTransformer`。
- guest transformer 是只读探针，返回 `null`，不修改字节码。

### 实测

- `[fabric-bootstrap] guest transformer installed: mcbridge-fabric-guest.jar (isolated classloader)`
- `[fabric-guest] saw net/minecraft/client/main/Main loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader bytes=21788`
- `[fabric-guest] saw net/minecraft/client/main/SilentInitException loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader bytes=627`
- `[fabric-guest] saw net/minecraft/SharedConstants loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader bytes=12976`
- `[fabric-guest] saw net/minecraft/network/chat/Component loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader bytes=13676`
- `Loading 66 mods:`
- `SuperPlayer[local:E:ce0cb435] logged in with entity id 42 at (2.5, 69.0, 6.5)`
- 没有 duplicate ASM，没有 `LoaderUtil.verifyClasspath`

### 证据

- 标题：`docs/evidence/fabric-phase05-title.png`（580,973 B，SHA256 `7E4BD45A2C7047E8EFCCE95F76E4DD4FF0143C3AE7A986D51424AB23F72B7D87`）
- 世界：`docs/evidence/fabric-phase05-world.png`（972,862 B，SHA256 `8A8D91424CF9E85A03C7A3AED0E47065BCCEDEDA9270A2A71DEB35D61AD9AA73`）
- 日志：`docs/evidence/fabric-phase05-launch.log`（32,245 B，SHA256 `2599E4C1D1058932A54D274F0689AFD524959474208AFB413A9FC13CA64199FD`）
- 断言：`docs/evidence/fabric-phase05-verification.txt`
- 详细记录：`fabric-poc/RESULT.md` 的“Phase 0.5”章节

### 产物

- `mcbridge-fabric-bootstrap.jar`：2,493 B，SHA256 `996EA9900A34640C44491EEFFDCF5E0318E1DA7DE5D023EAE8B63CE2BBBB53A4`
- `mcbridge-fabric-guest.jar`：378,512 B，SHA256 `31FB1D6AC672FE6879B839D0FAE41DDDD94E3F2EDBE9AC835A044B9C6D373472`
- `build.ps1`：新增 `fabricguest` 模块与 `pack_fabric_guest.py` 打包步骤。

### 结论

guest transformer 能通过 `Instrumentation` 看到 `KnotClassLoader` 加载的 Minecraft 类，同时它的 ASM 与 Fabric 的 ASM 完全隔离。Phase 1 的 FabricAdapter 可以直接复用这个挂载点，不需要替换 Knot。

## Phase 4 — 混合加载与 Differential Probe（2026-12-09）

### 实现

- `src/meta/mcbridge/meta/DifferentialProbe.java`：扫描 mods 目录，按 Fabric / NeoForge 元数据分类每个 jar，分别运行两个 adapter，断言路由不重叠，输出 JSON。
- `FabricAdapterImpl.filterFabricOnly`：含 `META-INF/neoforge.mods.toml` 的 merged jar 不再进入 Fabric 发现。
- `MetaHost` 统一 pipeline：`fabric-class-tweaker` → `neoforge-access-transformer`。
- `UnifiedMixinService`：Fabric / Neo mixin 配置在 Mixin 初始化后统一 flush。

### 实测

- 验收集 `mods-mixed6`：Fabric-only `placeholder-api` + 双元数据 `PlayerAnimationLibMerged`。
- `[meta] fabric adapter: mods=3 entrypoints=0 mixin_configs_registered=1 namespace=official`
- `[meta] neoforge adapter: mods=1 modlist=1 mixin_configs=1 mixin_configs_registered=1 at_files=1 errors=0`
- `[meta] mixin configs flushed=2`
- `Setting user: SuperPlayer`，标题 `title screen first frame`，随后 `logged in with entity id 42` 进入世界。
- DifferentialProbe：`jarsTotal=2 mergedJars=1 fabricOnlyJars=1 unclaimedJars=0`，`fabricActualMods=1`、`neoforgeActualMods=1`，`overlappingModIds=[]`，`pass=true`。
- 官方 Fabric 0.20.1 对同一目录在标题前失败：`player_animation_library` 依赖 `fabric-resource-loader-v1` 与 `fabric-command-api-v2`，验收集刻意未放 Fabric API；meta 将 merged jar 交给 FML，故不受该 Fabric 依赖影响。
- 官方 NeoForge 26.3.0.119 真实客户端启动成功：标题 `Minecraft NeoForge* 26.3`，底部 `NeoForge 26.3.0.119 (3 mods)`，world `entity id 74 at (2.5, 69.0, 6.5)`，`Loaded 1866 advancements`；`placeholder-api` 是 Fabric-only，产生 1 条预期 warning 后被跳过。
- 共享 tick probe `phase4probe-1.0.0.jar` 在官方 Fabric / 官方 NeoForge / meta 三个运行时都触发 tick 20 与 100，注册表快照均为 `items=1658 blocks=1286 entityTypes=161`。

### 证据

- 标题：`docs/evidence/meta-phase4-title.png`（703,760 B，SHA256 `53F556568E59E73EA0F8D55761A90591DD19254B3898C43A4274A478D627FC0D`）
- 世界：`docs/evidence/meta-phase4-world.png`（429,320 B，SHA256 `2A1A92F40DA090F76E08310989B51F0C5F00B3F7842AD429D29F954C05A8F0D6`）
- 日志：`docs/evidence/meta-phase4-launch.log`（447,344 B，SHA256 `179D4890FEFCE07AB938C79802A2D4EE0FC5A4F759BC19AD661AAE0F97C5E2B4`）
- 差分：`docs/evidence/meta-phase4-differential.json`（2,595 B，SHA256 `18CA1B019E59919FEB8A7AB7E8E3A4C2932417C8C5EAAAE2044B5858ECC8A947`）
- 官方 Fabric 对照：`docs/evidence/meta-phase4-official-fabric.log`
- 官方 NeoForge 标题：`docs/evidence/meta-phase4-neoforge-title.png`（534,574 B，SHA256 `0B1AAEABFB4018189CD03D3D2632D999F63FFDA53C12F7180279EF4D6689FF5D`）
- 官方 NeoForge 世界：`docs/evidence/meta-phase4-neoforge-world.png`（433,875 B，SHA256 `ECED997E666600F9A2BC3B6F6B90F36453A14005E0BE17654739AE5EDF03757D`）
- 官方 NeoForge 日志：`docs/evidence/meta-phase4-neoforge.log`（18,930 B，SHA256 `07FE7CA66653A9D6C470CC28A16356A019D7CFC27637200FFB4D483721E9D325`）
- 三路对比：`docs/evidence/meta-phase4-comparison.json`（`pass=true`，`unexplainedDifferences=[]`）
- 共享 probe 日志：`meta-phase4-probe-fabric.log` / `meta-phase4-probe-neoforge.log` / `meta-phase4-probe-meta.log`
- 共享 probe 对比：`docs/evidence/meta-phase4-probe-comparison.json`（`allThreeRegistryMatch=true`）
- 断言：`docs/evidence/meta-phase4-verification.txt`
- 发布资产下载核验：`docs/evidence/release-v0115-verify.txt`（11 个资产从 GitHub 重新下载；7 个核心产物与发布说明一致；11 个资产与本地副本逐字节一致）
- 详细记录：`docs/PHASE4.md`

### 限制

- 事件计数只覆盖共享 client tick mixin（tick 20/100），不是每个 mod event bus 回调的逐项计数。
- 注册表对比覆盖 items / blocks / entityTypes 与 advancement 数，不是完整注册表逐项 dump。
- Fabric API + Sodium 在 meta host 下仍有已知失败，不在本验收集内。

## v0.1.16 — 官方 Fabric 依赖与 TACZ 进世界崩溃链

### 官方 Fabric + `mods-mixed6`

- 问题不是 Fabric runtime 本身，而是 `mods-mixed6` 刻意没有 Fabric API；PAL 的 `fabric.mod.json` 硬依赖 `fabric-resource-loader-v1` 与 `fabric-command-api-v2`。
- 测试集：`E:\Minecraft\.minecraft\versions\26.3-Fabric\fabric-mixed6\mods`，包含原 `mods-mixed6` 两个 jar 与 `fabric-api-0.167.0+26.3.jar`。
- 实测：`Loading 56 mods:`，其中 `fabric-command-api-v2 3.1.3`、`fabric-resource-loader-v1 3.1.1`；`Setting user: SuperPlayer`、`Backend library: LWJGL 3.4.3-snapshot`、`Reloading ResourceManager: ... player_animation_library`、`OpenAL initialized`、`Sound engine started`、`Created: 2048x2048x4 ... blocks.png-atlas`。
- 日志：`docs/evidence/fabric-mixed6-title.log`（10,918 B，SHA256 `C56994ABAADBD8F1E357CFE1523E68E117E2C590058374FEA1D31CE8BBA44F09`）。

### TACZ Workbench Sync

- 根因是部署目录仍加载 v0.1.15 之前的旧 `mcbridge-stubs.jar` / `mcbridge-agent.jar`：`Version.parse` 缺失、`IConfigSpec.isEmpty` 缺失、`ItemModels.ID_MAPPER` AW 未生效，TACZ 主入口初始化失败。
- 同步修复了 `MixinBridge` 的 `$Anonymous$` 合成类登记：Unsafe 定义失败时不再把类标记为“已完成”，允许 `Options.<init>` TAIL 的 `privateLookupIn` 回退路径再次定义。
- 实测：全量 mods 进入世界 `entity id 52 at (2.5, 69.0, 6.5)`，随后出现 `[TaCZ Workbench Sync] 212 table recipes from server; ... received 203 ... decoded 203 ...; 4 workbenches`。
- 日志：`docs/evidence/tacz-workbench-sync-host.log`（542,457 B，SHA256 见 `docs/evidence/v0116-fixes.txt`）。
- 汇总：`docs/evidence/v0116-fixes.txt`。

### TACZ 进世界崩溃链

- `RenderPipelines.WORLD_TEXT_SNIPPET`：补 `fabric-transitive-access-wideners-v1.classtweaker:417` 的 transitive-accessible 规则。
- `EntityRenderState.setData`：新增 `fabric-rendering-v1` 嵌套模块，并用 ASM 注入 `FabricRenderState` 接口，委托 `Hook.renderState*`。
- `CreativeModeTabs` 内部合成类：`MixinBridge` 扫描 `$...$<hex>` 并向 Mixin `generateClass` 请求字节，用同包已加载类作为 `privateLookupIn` 锚点。
- `CreativeModeTab -> FabricCreativeModeTabImpl` 与 `CreativeModeTabAccessor` 强转：清 checkcast 后同步改写 StackMapTable；`setRow` / `setColumn` / `getPage` / `setPage` 改为 `Hook` 静态桥。
- `Holder.Reference.value()` 性能回归：注入改为 `Hook.resolveHolderProbe`，`VarHandle` 快读已绑定值，未绑定才走缓存 `Field` 的 `resolveHolder`。
- 实测日志：`docs/evidence/tacz-v0116-host.log`（610,394 B，SHA256 `46B59130C5E1837F543E9979D6D00CDDF0D5F507FCD6AA50DF8FE95DE56BB05B`），含 `paginate bridged`、`creative getPage bridged`、`[TaCZ Workbench Sync] ... decoded 203` 与 `entity id 105`。
- 截图：`docs/evidence/tacz-v0116-inventory.png`（创造物品栏“建筑方块”页正常，430,919 B，SHA256 `4328814F798BF766C3479776728872182B498411A711291E41D74B37C1D17509`）。
- 已知限制：`docs/evidence/tacz-v0116-search-missing.png`（404,099 B，SHA256 `6FA40B63FEFE0871B7F9925E6E1DC5AE0599B582A13B21C7D286854736B7BEBF`）显示“搜索物品”页物品格仍是黑紫缺失纹理，`TaczDynamicItemModel` 图标渲染未走通；开火/换弹未验证。
- 默认目录覆盖验证：`ModWeftInstaller.exe --cli --game-dir E:\Minecraft\.minecraft --version 26.3` 返回 0，`E:\Minecraft\.minecraft\mcbridge\install.json` 记录 `installerVersion=0.1.16`、`installedAt=2026-12-11 07:10:17`；重启后出现 `logged in with entity id 48`、`[TaCZ Workbench Sync] ... decoded 203`，按 E 打开物品栏正常，见 `docs/evidence/tacz-v0116-installed-inventory.png`（319,416 B，SHA256 `3F7A4703733060079F0AE71AFE04D9184B9F99207E2FB8DA3D7E6A2FED837995`），本次运行无新增崩溃报告。

