# 真实 Fabric Loader PoC 结果

日期：2026-12-08
结论：**可行。真实 Fabric Loader 0.20.1 已完整接管 26.3 的 Fabric 侧加载，现有 66 个模组成功加载，并进入单人世界。**

## 环境

- Minecraft 26.3，Java 25
- Fabric Loader 0.20.1
- Fabric API 0.167.0+26.3
- 关键模组：
  - Sodium 0.9.4-beta.2+mc26.3
  - Iris 1.12.3+mc26.3
  - TACZ 1.2.0+fabric.26.3.R1-hotfix
  - ModMenu 21.0.2
  - ForgeConfigAPIPort 26.3.1
  - placeholder-api 3.2.0+26.3
- 不加载 ModWeft javaagent，主类为 `net.fabricmc.loader.impl.launch.knot.KnotClient`
- 游戏目录：`E:\Minecraft\.minecraft\versions\26.3`
- 使用现有 `versions\26.3\mods`，没有单独复制模组

## 启动方式

`launch-fabric.ps1` 从 `26.3.json` 和 Fabric 版本 JSON 构造 classpath，直接启动 `KnotClient`，并使用：

- `--gameDir E:\Minecraft\.minecraft\versions\26.3`
- `--assetIndex 34`
- `--width 854 --height 480`
- 离线账号 `SuperPlayer`

启动命令：

```powershell
& 'C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\fabric-poc\launch-fabric.ps1'
```

## 实测结果

### 1. 全部模组被 Fabric Loader 识别

`fabric-launch.log` 开头：

```text
[21:26:08] [main/INFO]: Loading Minecraft 26.3 with Fabric Loader 0.20.1
[21:26:09] [main/INFO]: Loading 66 mods:
    - fabric-api 0.167.0+26.3
    - fabricloader 0.20.1
    - forgeconfigapiport 26.3.1
    - iris 1.12.3+mc26.3
    - modmenu 21.0.2
    - placeholder-api 3.2.0+26.3
    - sodium 0.9.4-beta.2+mc26.3
    - tacz 1.2.0+fabric.26.3.R1-hotfix
```

### 2. 标题界面正常

`docs/evidence/fabric-poc-title.png`

- 854×480
- 标题界面正常渲染
- 底部模组数为 66
- 没有 ModWeft 水印，确认未加载 ModWeft agent

### 3. 进入单人世界

`fabric-launch.log`：

```text
[21:29:54] [Server thread/INFO]: SuperPlayer[local:E:9aa7f964] logged in with entity id 40 at (2.5, 69.0, 6.5)
[21:29:54] [Server thread/INFO]: System chat: SuperPlayer加入了游戏
[21:29:54] [Render thread/INFO]: [TaCZ Workbench Sync] 212 table recipes from server; tacz namespace: received 203 (gun=70, attachments=107, ammo=25), decoded 203 (gun=70, attachments=107, ammo=25); 4 workbenches
[21:29:58] [Render thread/INFO]: [TACZ Scope] Pipeline prewarm: all 16 custom pipelines compiled.
```

窗口标题：`Minecraft* 26.3 - 单人游戏`

世界截图：`docs/evidence/fabric-poc-world.png`

- 白桦林世界正常渲染
- 快捷栏正常
- 右上角 TACZ 弹药 HUD 正常
- 没有黑屏，没有卡在加载界面

### 4. 没有新增崩溃报告

`crash-reports` 最新仍是 19:23:04 的旧报告；21:26 启动后没有新报告。

进入世界后日志里没有 `ERROR` / `FATAL` / `Exception`，只有一条 TACZ 的方块 ID 映射警告：

```text
[21:29:58] [Render thread/WARN]: Error while parsing the block ID map entry for "block.10104":
[21:29:58] [Render thread/WARN]: - The block minecraft:stone_slab has no property with the name variant, ignoring!
```

## 非致命问题

以下问题不影响进入世界：

1. `tacz` 的 ModMenuApi 实现抛 NPE，ModMenu 将其标记为 broken；游戏继续运行。
2. 离线账号访问 Mojang / Realms 返回 401，属预期。
3. Iris 光影包变量警告 `Unknown variable: BIOME_ICE_CAVES`，以及 `Requested post effect does not exist: minecraft:end_of_frame`，与 ModWeft 路线下的旧警告一致。
4. Sodium 检测到 `AMD_GAME_OPTIMIZATION_BROKEN` 并启用 workaround。

## 与 ModWeft 路线的关系

这次 PoC 证明：

- Fabric 侧的 entrypoint、Mixin、Access Widener、Fabric API 模块依赖、资源重载、网络同步不需要 ModWeft 再补桩。
- Sodium / Iris / TACZ / ModMenu / ForgeConfigAPIPort 可以在真实 Fabric Loader 下共存并进入世界。
- 之前 TACZ `Version.parse`、Iris entrypoint、ForgeConfigAPIPort `PacketListenerExtensions` 这类问题，在真实 Fabric Loader 下由 Fabric 自己处理，不再需要逐个补 stub。

## 产品化还需要做的事

1. **避免 Fabric 配置继承 ModWeft javaagent**：Fabric 版本 JSON `inheritsFrom: 26.3`，会继承 `26.3.json` 里的 `-javaagent`。正常启动器若直接启动 Fabric 配置，可能同时加载 ModWeft agent。需要在 agent 内检测 `KnotClient` 并直接跳过 transform，或为 Fabric 配置提供不继承 javaagent 的独立版本 JSON。
2. **安装器集成**：把 Fabric Loader 库、版本 JSON、启动参数纳入 ModWeftInstaller，而不是依赖手工脚本。
3. **Forge 侧保留原路线**：Fabric 配置只跑 Fabric 模组；Forge/NeoForge 模组仍由 ModWeft 的 Forge 兼容层处理，二者不要在同一进程里重复 transform。
4. **发布前回归**：用安装器安装后从 PCL / 官方启动器启动 Fabric 配置，复测 66 模组、进世界、ModMenu、Iris 设置界面。

## 证据文件

- `docs/evidence/fabric-poc-title.png`（629,146 B，SHA256 `B552CF4ECD082C7817ABEF0E07847B739692B9FE9B513AAEAA81A4E4FE30EC27`）
- `docs/evidence/fabric-poc-world.png`（945,205 B，SHA256 `7504B46AEAD81E21D3E0317F7CD489BA9FD10A3006D3CA55E9B49F32623D2F55`）
- `docs/evidence/fabric-poc-launch.log`（32,135 B，SHA256 `FD460FE088C432554A54CD928E0308988345EFFB8C55BDE2040FF8B68C7259C4`）

## 正常启动器继承 `-javaagent` 的验证（失败）

用 `launch-fabric.ps1 -WithAgent` 模拟“Fabric 配置继承 26.3 的 javaagent”场景。结果：Fabric 在 `Knot.<clinit>` 阶段直接退出，未到标题界面。

stderr：

```text
Exception in thread "main" java.lang.ExceptionInInitializerError
	at net.fabricmc.loader.impl.launch.knot.KnotClient.main(KnotClient.java:23)
Caused by: java.lang.IllegalStateException: duplicate ASM classes found on classpath:
  jar:file:/E:/Minecraft/.minecraft/libraries/org/ow2/asm/asm/9.10.1/asm-9.10.1.jar!/org/objectweb/asm/ClassReader.class,
  jar:file:/E:/Minecraft/.minecraft/mcbridge/mcbridge-agent.jar!/org/objectweb/asm/ClassReader.class,
  jar:file:/E:/Minecraft/.minecraft/mcbridge/asm-9.10.1.jar!/org/objectweb/asm/ClassReader.class
	at net.fabricmc.loader.impl.util.LoaderUtil.verifyClasspath(LoaderUtil.java:83)
```

此外 agent 在 Fabric 启动时先报：

```text
[mixin] real Mixin unavailable, falling back to legacy:
java.lang.NullPointerException: Cannot invoke "java.util.Map.get(Object)" because the return value of
"net.fabricmc.loader.impl.launch.FabricLauncherBase.getProperties()" is null
```

结论：**不能让包含 shaded ASM 的完整 ModWeft agent 作为 Fabric 配置的 `-javaagent`。** JVM 会把 agent jar 追加到 system classpath，Fabric 的 `LoaderUtil.verifyClasspath` 仍会扫描到它；仅在 `Agent.premain` 最前面检测 Knot 并返回，只能阻止 ModWeft 继续注入，不能消除 duplicate ASM。Fabric host 模式必须换成一个不含 ASM/Mixin/stub 的独立最小 agent，详见下一节 Phase 0。

证据：

- `docs/evidence/fabric-poc-inherited-agent.err.log`（712 B，SHA256 `B96B63E4AED6B6DF911B71885D4EFF526D43C3DF862D7AA41B932A5EEA95E864`）
- `docs/evidence/fabric-poc-inherited-agent.log`（356,524 B，SHA256 `029D3DD2B1F1095349DA8297569F10BC397356739081D61AFD9CE47F180DF161`）

## Phase 0：Fabric host + 最小 bootstrap agent（通过）

Phase 0 的目标不是让 ModWeft 接管 Fabric，而是先证明：**Fabric Loader 启动时，ModWeft 的 agent 可以存在，且不破坏 Fabric 的 classpath/Mixin 启动。**

### 关键结论

`-javaagent` 的 jar 会被 JVM 追加到 system classpath。即使 `Agent.premain` 在检测到 `KnotClient` 后立即 return，Fabric 仍会在 `Knot.<clinit>` 的 `LoaderUtil.verifyClasspath` 中看到完整 agent jar 里的 `org/objectweb/asm/ClassReader.class`，报 duplicate ASM。因此：

- **完整 `mcbridge-agent.jar` 不能直接用于 Fabric 配置。**
- **最小 `mcbridge-fabric-bootstrap.jar` 可以用于 Fabric 配置。** 它只有 `mcbridge/fabricbootstrap/FabricBootstrapAgent.class`，没有 ASM、Mixin、Fabric stub。
- 真正要嵌入 Fabric 时，guest transformer 必须放在另一个独立 jar / classloader 中，等 Fabric 启动后再挂入；不能塞进 Fabric 的 `-javaagent` jar。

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
- 没有 `duplicate ASM classes found on classpath`，没有 `LoaderUtil.verifyClasspath`
- 标题界面显示 `Minecraft 26.3（66 个模组）`
- 进入单人世界，白桦林正常渲染

证据：

- `docs/evidence/fabric-phase0-title.png`（544,995 B，SHA256 `5A5E55CBBF4E936BA5D129B19610B8F9FBCD5857B6A4089F9C773AB938E5282A`）
- `docs/evidence/fabric-phase0-world.png`（973,435 B，SHA256 `791B0C48CFF811E1407C09D426FB88ED8EBC0A17EECD79B2AEF40D122B8E906F`）
- `docs/evidence/fabric-phase0-launch.log`（31,112 B，SHA256 `A749DB63738E13993E930D64DA8666B6E4724E27FCB3D2CF3F88C7812840A02B`）
- `docs/evidence/fabric-phase0-verification.txt`

### 构建集成

`build.ps1` 新增 `fabricbootstrap` 模块，构建时生成：

- `out/jars/mcbridge-fabric-bootstrap.jar`（Phase 0 初始版本 1,508 B；Phase 0.5 加入 guest loader 后 2,493 B，SHA256 `996EA9900A34640C44491EEFFDCF5E0318E1DA7DE5D023EAE8B63CE2BBBB53A4`）
- 正常部署时同步到 `E:\Minecraft\.minecraft\mcbridge\mcbridge-fabric-bootstrap.jar`

这个 jar 是 Phase 1 `FabricAdapter` 的挂载点：后续 guest transformer / FabricAdapter 从独立 classloader 加载，不再碰 Fabric 的 `-javaagent` classpath。

## Phase 0.5：Fabric guest transformer 隔离（通过）

### 目标

证明 guest transformer 可以在 Fabric Knot 启动后挂入，且它自己的 ASM 不进入 Fabric 的 system classpath。

### 实现

- `mcbridge-fabric-bootstrap.jar`：仍然只有 `FabricBootstrapAgent`，无 ASM/Mixin/stub。
- `mcbridge-fabric-guest.jar`：包含 `mcbridge/fabricguest/FabricGuestTransformer.class` 和 `org/objectweb/asm/*`。
- bootstrap 用 `URLClassLoader(parent=platform)` 加载 guest jar，再 `Instrumentation.addTransformer`。
- guest transformer 只读取 `net.minecraft.*` 的类名和字节数，返回 `null`，不修改字节码。

### 实测

- bootstrap：`[fabric-bootstrap] guest transformer installed: mcbridge-fabric-guest.jar (isolated classloader)`
- guest 看到 Minecraft 类：
  - `net/minecraft/client/main/Main`，`loader=net.fabricmc.loader.impl.launch.knot.KnotClassLoader`，21,788 B
  - `net/minecraft/client/main/SilentInitException`，627 B
  - `net/minecraft/SharedConstants`，12,976 B
  - `net/minecraft/network/chat/Component`，13,676 B
- `Loading 66 mods:`
- `SuperPlayer[local:E:ce0cb435] logged in with entity id 60 at (2.5, 69.0, 6.5)`
- 没有 duplicate ASM，没有 `LoaderUtil.verifyClasspath`
- 标题界面 `Minecraft 26.3（66 个模组）`，进入单人世界正常

### 证据

- 标题：`docs/evidence/fabric-phase05-title.png`（580,973 B，SHA256 `7E4BD45A2C7047E8EFCCE95F76E4DD4FF0143C3AE7A986D51424AB23F72B7D87`）
- 世界：`docs/evidence/fabric-phase05-world.png`（972,862 B，SHA256 `8A8D91424CF9E85A03C7A3AED0E47065BCCEDEDA9270A2A71DEB35D61AD9AA73`）
- 日志：`docs/evidence/fabric-phase05-launch.log`（32,245 B，SHA256 `2599E4C1D1058932A54D274F0689AFD524959474208AFB413A9FC13CA64199FD`）
- 断言：`docs/evidence/fabric-phase05-verification.txt`

### 结论

- Fabric 的 `-javaagent` classpath 和 guest transformer classloader 已经分离。
- guest transformer 能看到 `KnotClassLoader` 加载的 Minecraft 类，说明后续 FabricAdapter 可以在不替换 Knot 的前提下做 patch。
- 当前 guest 仍是只读探针；Phase 1 要把它替换成真正的 FabricAdapter（AW、mixin 配置、入口/注册桥）。
