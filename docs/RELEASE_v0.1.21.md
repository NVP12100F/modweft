# ModWeft v0.1.21

这一版只做一件事：把 Fabric 的服务端生命周期四个事件真正派发出去，并且留下可以逐行核对的时间戳。

## 修了什么

`ServerLifecycleEvents` 的四个事件以前从来没有派发过：STARTING / STARTED 没人发，STOPPING / STOPPED 更是连入口都没有。这一版把它们补齐：

| 事件 | 注入点 | 实测时间戳 |
| --- | --- | --- |
| `SERVER_STARTING` | `IntegratedServer.<init>` TAIL | 23:25:45 |
| `SERVER_STARTED` | `IntegratedServer.initServer()Z` TAIL | 23:25:48（Server thread） |
| `SERVER_STOPPING` | 关窗口 → `fireFabricClientStopping` | 23:27:39 |
| `SERVER_STOPPED` | 同上，STOPPING 之后 | 23:27:39 |

同一份日志里 `CLIENT_STARTED` 是 23:25:22、`CLIENT_STOPPING` 是 23:27:39，四个服务端事件夹在中间，顺序完整。

派发器会先反射拿 `ServerLifecycleEvents.<field>`，调 `invoker()`；真实 Fabric API 的 invoker 是动态代理，按方法名 + 单参 + 参数类型匹配后调用；只有我们自己的 `Event` 桩时退回遍历 `listeners()`。四个事件各有一个防重布尔，重复触发不会二次派发。

## 为什么不用 `MinecraftServer` 做注入点

试过，都失败，写在这里免得以后重踩：

- `MinecraftServer.tickServer` HEAD 注入 → `VerifyError: Inconsistent stackmap frames at branch target 109`（栈上是 `{String, integer}`），整次世界加载失败。
- `MinecraftServer.loadLevel` HEAD / TAIL 注入 → 我们的事件能打出来，但同一位置 TAIL 上 hello 测试模组的 `ServerMixin` 被挤掉，`[hello] world loaded` 消失，测试判定世界没加载。
- `IntegratedServer.<init>` + `initServer()` → 干净。它本身不是 Mixin 目标，构造器和 `initServer` 上没有别的模组抢点，hello 的探针完好。

## 停机事件怎么触发的

`MinecraftServer` 整个类被 Mixin 重写过，`stopServer` 上的钩子留不住，所以停机改成两个触发点：

1. 回到主菜单时 `agent:title-init` 分支里检查一次（世界已经关了）。
2. JVM 关闭钩子里强制派发一次，`force=true` 时不看当前是否还在世界里。

这次的证据走的是第 2 条：给游戏窗口发 `WM_CLOSE`，游戏正常走 `Stopping!`，然后 STOPPING / STOPPED / CLIENT_STOPPING 依次打出来。

## 实测

Fabric 侧，模组目录 = `fabric-api 0.167.0+26.3` + `lithium 0.26.4` + `hello 1.0.0`：

- 主菜单水印 `已修改 / ModWeft v0.1.21`
- 世界创建成功，hello 探针 `[hello] world loaded` 正常
- 四个服务端事件全部派发，日志见 `docs/evidence/fabric-lifecycle-v0121.log`
- 世界截图：`docs/evidence/fabric-v0121-world.png`

NeoForge 侧回归（`test-forge10.ps1 -Loader neoforge -Only appleskin -WaitSeconds 130`）：

| Mod | Status | Loaded | Ctor | World | Shot | Crash |
| --- | --- | --- | --- | --- | --- | --- |
| appleskin | PASS | True | True | True | True | False |

耗时 132.3 秒。说明 `IntegratedServer` 注入对 NeoForge 路径没有副作用。

## 还没做的

这一版没碰下面三块，下一版继续：

- Fabric attachment 只有内存 map，没有 NBT 持久化，注销重进就丢。
- NeoForge 的能力系统（`BlockCapability` / `ItemCapability` / `EntityCapability`、`RegisterCapabilitiesEvent`）还没实现。
- FML 的 module layer 没有启动，`FMLLoader` 那套语义还是空的。

## 产物

| 文件 | 字节 | SHA-256 |
| --- | --- | --- |
| ModWeftInstaller.exe | 3051520 | D30EB73E AC61F45F FE7CEC11 8E139719 3DC02789 03419419 6C822948 1B74F4E0 |
| mcbridge-agent.jar | 3001829 | 5F23C48D F4B55343 115E4ABA 43682FE9 1A36F81F B19E3D49 D31FDD09 A03372D1 |
| mcbridge-agent-meta.jar | 2918370 | 46095E05 A5C3F36B 7522B185 A94CB984 4BD256EB C3469664 54B50AE3 2A9A0321 |
| mcbridge-stubs.jar | 21977 | 4EB4825A 6ED48BB9 8F6AA36F F21674BE B2CDC661 518005C8 0D068A9B FB45D5DD |
| mcbridge-fabric-adapter.jar | 11128 | 2B6D4BF7 602D899B 5166A8F1 32CCD896 15822035 E9AAC1A8 1A11459D FFD41AB7 |
| mcbridge-neoforge-adapter.jar | 5976 | 0A6FAC92 1972D998 A3CECFE4 B1B84037 76278032 C94D10FC 1B8E2F65 EBF05F73 |
| mcbridge-fabric-guest.jar | 378512 | BB182EF8 BC989963 8F02686A 0C8D87B0 D9FEA393 12CB9DDF F8E90717 9138B60A |
| mcbridge-fabric-bootstrap.jar | 2493 | 7BB20692 7549B3D2 9D152F4C 7822742A 84F14CEC 64C9A89D ADF729C1 F8DAFB47 |