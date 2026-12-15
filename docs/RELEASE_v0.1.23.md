# ModWeft v0.1.23

这一版把 Fabric attachment 的持久化补上了：以前 attachment 只活在内存 map 里，退出重进就没了；现在它跟着实体一起存读档。

## 怎么做的

mcbridge 的 attachment 不是 Fabric 自己那份实现，而是 `Hook.ATTACHMENTS` 里的一个弱引用表（`Entity` 上补 `getAttached` / `setAttached` / `hasAttached` 三个桥方法）。问题是 Fabric 的持久化挂在他们自己的 mixin 上，读不到我们这张表。

所以给 `Entity` 加两个注入点：

| 方法 | 注入 | 动作 |
| --- | --- | --- |
| `saveWithoutId(ValueOutput)` | HEAD | `Hook.captureAttachments` |
| `load(ValueInput)` | HEAD | `Hook.restoreAttachments` |

序列化本身不重写，直接调 Fabric 自己的 `AttachmentSerializingImpl`：

- `hasPersistentAttachments(IdentityHashMap)` 先判断有没有声明 `persistent` 的类型，没有就直接跳过，不写空壳。
- `serializeAttachmentData(ValueOutput, IdentityHashMap)` 写盘。
- `deserializeAttachmentData(ValueInput)` 读回来，整张表替换到 `ATTACHMENTS`。

没装 fabric-api 时这几个类不存在，`ClassNotFoundException` 直接吞掉，原版和 Neo 环境不受影响。

`ClassFile` 新加了一个 `injectHeadWithThisAndArg`：`ldc_w marker; aload_0; aload_1; invokestatic`，正好 8 字节，和现有 `INJECT_LEN` 对齐。Entity 的存读档都需要"是哪个实体 + 拿到哪个 IO 对象"，只传 `this` 或只传参数都不够。

## 实测

专门写了探针模组 `attachprobe`（`src\attachprobe`），在服务器第一次 tick 时拿玩家实体做一轮"写 → 存 → 清 → 读"：

```
[agent] Entity attachment save hook installed
[agent] Entity attachment load hook installed
[attachprobe] tag has attachment = true
[attachprobe] after clear = -1
[attachprobe] restored = 7
[attachprobe] result = PASS
```

- `tag has attachment = true`：`saveWithoutId` 之后 NBT 里真的有 `attachprobe:visits`。
- `after clear = -1`：把内存里的值改成 -1，确认不是"读的时候根本没清"。
- `restored = 7`：拿刚写出的 NBT 调 `load`，值回到 7。

全程不重启进程，也不需要落盘等下次启动。

## 回归

| 测试 | 结果 | 耗时 |
| --- | --- | --- |
| Fabric `lithium`（`test-known10.ps1 -Only lithium`） | PASS，Loaded/World/Shot 全 True | 142.3s |
| NeoForge `appleskin`（`test-forge10.ps1 -Loader neoforge -Only appleskin`） | PASS，Loaded/Ctor/World/Shot 全 True | 122.4s |

Fabric 那条是关键：Entity 是几乎所有模组都会碰的类，注入点加在 `saveWithoutId` / `load` 的 HEAD，lithium 仍然正常进世界、正常截图。

## 还没做的

FML 的 module layer 没有启动，`FMLLoader` 那套语义还是空的。这一块不是补几个类能解决的：要真跑 FML module 系统，等于把 NeoForge 的模块发现、`IModLocator`、`IModProvider` 整条链路重写一遍，短期只能维持"类和方法在、语义近似"。

## 产物

| 文件 | 字节 | SHA-256 |
| --- | --- | --- |
| ModWeftInstaller.exe | 3063808 | 559BB870 70DF43AB F2DE525A 33F932FC 42D2DE84 55AEFF6E 34E2A333 7455C665 |
| mcbridge-agent.jar | 3013770 | C9897FF3 93BF71DD AC6438FA FC8CD575 DDAB6CCF 7511AB89 A9803C54 2048FB83 |
| mcbridge-agent-meta.jar | 2920082 | DAC175DC F96C7F3C B296340B 35642B23 50C637F0 441502DE F5D12056 43757C85 |
| mcbridge-stubs.jar | 21977 | 44009F7F 7F4E1F35 76103C27 B252B9A7 2C8B0CCF 84AA034C 8101A6C2 3F91380C |
| mcbridge-fabric-adapter.jar | 11128 | D8D0F737 5D77A5BE C0914ACA 20918C68 84E6F2C3 8CF6479C 39567E9C 7999E34B |
| mcbridge-neoforge-adapter.jar | 5976 | 6E14CFBA EE7C1804 E20A5A34 505ADA89 4160EFEF 78BD0822 330F63EB BABD6906 |
| mcbridge-fabric-guest.jar | 378512 | 10574FEF 0E5A9126 098BB1E2 7B64C88A 4A0E49B5 1AC49A6C E3A853DD 54F8CC23 |
| mcbridge-fabric-bootstrap.jar | 2493 | CFACFBD8 F667925B 60CD01B2 3A5C04FB 520DE519 D31C3229 31243588 A35B0EB2 |

证据：`docs/evidence/fabric-attachment-v0123.log`、`docs/evidence/fabric-lithium-v0123.log`、`docs/evidence/neo-appleskin-v0123.log`。