# ModWeft v0.1.22

这一版补 NeoForge 的能力系统，让用 `BlockCapability` / `ItemCapability` / `EntityCapability` 的模组不再 `NoClassDefFoundError` 或 `NoSuchMethodError`。

## 加了什么

四个能力类，签名对齐 NeoForge 26.3.0.119 的 universal jar：

| 类 | 关键方法 |
| --- | --- |
| `BlockCapability<T, C>` | `create` / `createVoid` / `createSided`、`getCapability(Level, BlockPos, BlockState, BlockEntity, C)`、`getAll`、`getAllProxyable`、`isProxyable` |
| `ItemCapability<T, C>` | `create` / `createVoid`、`getCapability(ItemStack, C)`、`getAll` |
| `EntityCapability<T, C>` | `create` / `createVoid` / `createSided`、`getCapability(Entity, C)`、`getAll` |
| `RegisterCapabilitiesEvent` | `registerBlock` / `registerBlockEntity` / `registerItem` / `registerEntity`、`isXxxRegistered`、`setProxyable` / `setNonProxyable` |

`BaseCapability`、`ICapabilityProvider`、`IBlockCapabilityProvider` 也在，形状和真实 NeoForge 一致。

## getCapability 是怎么接上的

真实 NeoForge 是往 `Level` / `BlockEntity` / `ItemStack` / `Entity` 里打补丁加 `getCapability` 方法，模组直接 `invokevirtual`。ModWeft 不打方法，改成挂一个带 default 方法的接口 `ICapabilityHolder`：

- 五个重载：`Level` 的五参版和三参版、`BlockEntity` 的两参版、`ItemStack` 的两参版、`Entity` 的两参版。
- 默认实现直接查对应 Capability 的 provider 表，`Level` 版会补 `getBlockState` / `getBlockEntity`。
- Agent 在 `mcbridge.platform` 含 `neo` / `forge` 且系统 classpath 上有 `BlockCapability.class` 时，把这四个类都挂上接口。

日志里能逐类看到：

```
[agent] capability holder added to net/minecraft/world/entity/Entity
[agent] capability holder added to net/minecraft/world/level/Level
[agent] capability holder added to net/minecraft/world/level/block/entity/BlockEntity
[agent] capability holder added to net/minecraft/world/item/ItemStack
```

## 注册窗口

`fireNeoCapabilityEvents()` 在 `RegisterEvent` 之后派发一次 `RegisterCapabilitiesEvent`，走 Neo 事件总线。真实 NeoForge 的构造器是包私有的，这里用 `getDeclaredConstructor` + `setAccessible`，两条路径都能进。

## 实测

写了一个专门的探针模组 `capneo`（`src\capneo`，打进 `capneo-1.0.0.jar`）：注册一个只对 `minecraft:stick` 生效的 `ItemCapability`，然后查三件事。

```
[capneo] registered item capability provider for minecraft:stick
[capneo] stick registered = true
[capneo] dirt registered  = false
[capneo] ItemStack.getCapability resolved = true
[capneo] result = PASS
```

- `stick registered = true`：provider 真的落到了能力的表里，`RegisterCapabilitiesEvent` 派发有效。
- `dirt registered = false`：只对注册过的物品生效，没有误伤。
- `ItemStack.getCapability resolved = true`：`ItemStack.class.getMethod("getCapability", ItemCapability.class, Object.class)` 能找到方法，说明接口 default 方法确实被挂上去了。

探针不构造 `ItemStack`：注册窗口跑在注册表 bootstrap 里，那时物品组件还没绑定，`new ItemStack(...)` 会抛 `Components not bound yet`，这一点在调试里踩过两次，写进注释了。

NeoForge 回归（`test-forge10.ps1 -Loader neoforge -Only appleskin -WaitSeconds 125`）：

| Mod | Status | Loaded | Ctor | World | Shot | Crash |
| --- | --- | --- | --- | --- | --- | --- |
| appleskin | PASS | True | True | True | True | False |

耗时 127.2 秒，`RegisterCapabilitiesEvent dispatched` 和 `ModWeft v0.1.22` 水印都在日志里。

## 还没做的

- Fabric attachment 只有内存 map，没有 NBT 持久化，注销重进就丢。
- FML 的 module layer 没有启动，`FMLLoader` 那套语义还是空的。

## 产物

| 文件 | 字节 | SHA-256 |
| --- | --- | --- |
| ModWeftInstaller.exe | 3062784 | 5994B588 662830D9 B6140EC1 CF22DBEA 3136077A 16CDCCB8 DA582978 98A045AA |
| mcbridge-agent.jar | 3012669 | E038F5DD 0DC1CD94 A0EC9A27 0CF9D84D DFC5A290 363735B5 49DDB81B BCA5CF2B |
| mcbridge-agent-meta.jar | 2918981 | 3EEC825B 202B42C4 CEC2A903 C7B36DF3 224C504E DD1801D8 A057F041 8851F205 |
| mcbridge-stubs.jar | 21977 | D94194C8 C728F9C1 04358931 C83AB972 82EFB54B D34E8A4E 200A97BA 4EE15A4A |
| mcbridge-fabric-adapter.jar | 11128 | 5F9A2DE8 DF7422FD 37FF2E99 B50A5F35 D840A28D 7140380E A92AEB5F 53A5CD01 |
| mcbridge-neoforge-adapter.jar | 5976 | EAED326B 8E407BD3 6D0709CB 19B96305 CE0FB02A A38E3E81 B6E11935 91F143D8 |
| mcbridge-fabric-guest.jar | 378512 | C79944B2 E8FA5BF4 6E937F0E F71403E0 AE5C01BF 02120620 C2ED7558 B7EECE23 |
| mcbridge-fabric-bootstrap.jar | 2493 | 1B53BA41 9B919A0A 72A6F89C 489FEE9C 7BCA3A99 9004A3AF 1D7E8F98 21B184FB |

证据日志：`docs/evidence/neo-capability-v0122.log`、`docs/evidence/neo-appleskin-v0122.log`。上一版的 Fabric 生命周期证据仍在 `docs/evidence/fabric-lifecycle-v0121.log`。