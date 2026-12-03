# 发布证据：v0.1.1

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
