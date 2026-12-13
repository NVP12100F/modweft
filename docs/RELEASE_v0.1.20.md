# ModWeft v0.1.20

版本：`0.1.20`
日期：2026-12-13
仓库：<https://github.com/NVP12100F/modweft>

这一版把 NeoForge 的事件、AT 和注册窗口补到能跑真实模组，Fabric 侧继续做回归。不是把 FML/NeoForge 整个加载器搬进来，仍是在原版 26.3 进程里用 agent 补语义。

## 修了什么

- **NeoForge 事件总线可用**：`EventPriority`、`ICancellableEvent`、`SubscribeEvent.priority/receiveCanceled`、`IEventBus` 常用签名、`EventBus.register(Object/Class)`、优先级排序、取消状态、`unregister`。
- **NeoForge 生命周期**：`FMLCommonSetupEvent`、`FMLClientSetupEvent`、`FMLLoadCompleteEvent` 反射派发；`@EventBusSubscriber` 扫描 NeoForge jar。
- **NeoForge AT 真正生效**：解析 `META-INF/accesstransformer.cfg` 的 class/method/field 规则，在类加载时应用。修了 AT 结果在 `transformClass` 早退分支被丢掉的问题——AppleSkin 的 `DebugScreenEntries.register` 不再 `IllegalAccessError`。
- **`ScreenEvent` 最小实现**：补 `MouseButtonPressed/Released/Scrolled/Dragged` 及 Pre/Post，MouseTweaks 构造器不再因为解析监听方法参数而 `NoClassDefFoundError`。
- **`RenderTooltipEvent.GatherComponents`**：AppleSkin 工具提示监听器可加载。
- **`RegisterEvent` 派发**：模组构造完成后，对 95 个注册表派发 NeoForge `RegisterEvent`。
- **Fabric 客户端停止事件**：JVM shutdown hook 派发 `ClientLifecycleEvents.CLIENT_STOPPING`。
- **纯 Neo 模式守卫**：没有 Fabric API 时，`CreativeModeTab`、`EntityRenderState`、配方/模型相关补丁走原版路径，不再假失败或崩溃。
- **`TitleScreen.init` 早退修复**：hello 的 `WorldEntryMixin` 不再被专用 hook 吞掉。

## 实测

### NeoForge 10 模组

最终构建（206 类 `mcbridge-agent.jar`）跑完 10 个 NeoForge 模组，全部进世界并截图：

| 模组 | 结果 |
|---|---|
| AppleSkin | PASS |
| Cloth Config | PASS |
| Clumps | PASS |
| Controlling | PASS |
| EntityCulling | PASS |
| FerriteCore | PASS |
| ImmediatelyFast | PASS |
| Lithium | PASS |
| MouseTweaks | PASS |
| No Chat Reports | PASS |

AppleSkin 日志里 `AT applied 1 change(s) to net.minecraft.world.food.FoodData` 和 `DebugScreenEntries` 的 private 方法访问错误消失；MouseTweaks 从 `Ctor=False` 变为 `Ctor=True`。

### Fabric 冒烟

`lithium`、`appleskin` 两个 Fabric 模组均 `Loaded/World/Shot=True`，`Crash=False`。

### 证据

- Neo 结果：`docs/evidence/neo10-v0120-final.log`
- Fabric 冒烟：`docs/evidence/fabric-smoke-v0120.log`
- 单模日志：`results/neoforge10/*.log`
- 世界截图：`docs/evidence/neo-v0120-world.png`
- 主菜单水印：`docs/evidence/neo-v0120-title.png`

## 仍然没补齐的

- Fabric 服务端生命周期 `SERVER_STARTING/STARTED/STOPPING/STOPPED` 还没有在不破坏 hello `ServerMixin` 的前提下派发。
- Fabric attachment 还是内存 map，没有 NBT 持久化和跨端同步。
- NeoForge 新版 `BlockCapability/ItemCapability/EntityCapability` 能力系统没有实现；`RegisterCapabilitiesEvent` 还没有真实注册窗口。
- FML 的 module layer、`FMLLoader`、NeoForge 自带 Mixin bootstrap 没有启动；这是“补语义”，不是“完整 FML”。
- Iris 光影下 TACZ 的 `hand_cutout` 仍要 `enableShaders=false` 规避；TACZ ModMenu 集成仍会报 `broken implementation of ModMenuApi` 的 NPE，不影响游戏。

## 资产

| 文件 | 字节 | SHA-256 |
|---|---:|---|
| `ModWeftInstaller.exe` | 3,049,984 | `A800F4B688BA33397B5B4A3DBE152E02DA90AC9ABB13EF35FCEB3344652F6A77` |
| `mcbridge-agent.jar` | 3,000,180 | `B8F7E9BEFF149E54BAB73EEAD766A3C627D09E6C0E44D9A59395A4587ABFAD21` |
| `mcbridge-agent-meta.jar` | 2,916,721 | `6E1F6F5344BD05EED208C4B688728D5CACFEB26DCA629B69DFF19AD60AAC7E2E` |
| `mcbridge-stubs.jar` | 21,977 | `AD377705FD3DDB8684A2DEF4D6F3481054B07D89098537621586BBB53D4E83F4` |
| `mcbridge-fabric-adapter.jar` | 11,128 | `2D5E3BB6C8D3062EEB2156BEB149EFDF8D3457A47A4F19C327F393C5CB681A61` |
| `mcbridge-neoforge-adapter.jar` | 5,976 | `1BF8981714D639AED2EC8FA6171AFD51B33C5D97735FB9A5E1248CE7351823E9` |
| `mcbridge-fabric-guest.jar` | 378,512 | `AD189B241AC645E479B785A759592409524ED2ADAC0D51A8BB69BA6B9B9BD626` |
| `mcbridge-fabric-bootstrap.jar` | 2,493 | `DEA4FBAA69F63639371BBB899354E8669CD3C19632ABCAC1273AE293B5415E79` |
