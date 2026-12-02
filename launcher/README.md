# CrossLoader

一个入口，加载 **Forge / Fabric / NeoForge** 三种模组。

---

## 先讲清楚一件事：为什么它不是"一个能同时装三种模组的加载器"

这三种加载器在 JVM 层面是**互斥**的，不是配置问题，是架构问题：

| 冲突点 | 说明 |
|---|---|
| 主类入口 | Fabric 用 `KnotClient`，Forge/NeoForge 用 `BootstrapLauncher`，都在 `net.minecraft.client.main.Main` 之前接管 |
| 类转换 | Fabric 用 Mixin + `ClassLoader` 拦截；Forge/NeoForge 用 `ModLauncher` 的 `ITransformationService`，两套转换链会互相踩 |
| 模组发现 | 各自的元数据格式（`fabric.mod.json` / `mods.toml`）与依赖图完全独立 |
| 模块系统 | Forge 1.17+ 用 JPMS `--module-path` 装载，Fabric 不用 |

所以"一个能加载三种模组的加载器"唯一可行的形态是：**统一入口 + 按归属分派到对应加载器实例**。本工具就是这个东西——它扫描你的 mods 目录，识别每个 jar 是谁家的，然后帮你装好匹配的加载器、拼出正确的启动命令。

> 真要做进程内混合，只有 Sinytra Connector 这类项目干过，而且它只能把 Fabric 模组挂到 NeoForge 上跑，不是三合一。

## 它怎么判断一个 jar 属于谁

按 jar 内文件的存在性与内容特征逐级判定：

| 优先级 | 依据文件 | 判定 |
|---|---|---|
| 1 | `fabric.mod.json` | Fabric（若含 `quilt_loader` 字段则标 Quilt） |
| 2 | `META-INF/neoforge.mods.toml` | NeoForge |
| 3 | `META-INF/mods.toml` | 看依赖里写 `modId="forge"` 还是 `"neoforge"` 来区分 |
| 4 | `mcmod.info` / `FMLCorePlugin` 清单 | 旧版 Forge（1.7.10 ~ 1.12.2） |
| 5 | `pack.mcmeta` / `shaders/` | 资源包 / 光影，不算模组 |

第 3 条是整个识别里唯一有难度的地方：Forge 和 NeoForge 的 `mods.toml` 是同一套格式，`modLoader` 都叫 `"javafml"`，只能靠依赖声明里的 modId 分辨。

同时兼容两类版本约束语法：Forge/NeoForge 的 Maven 区间（`[1.20.1,1.21)`）和 Fabric 的谓词（`>=1.20.1 <1.21`、`~1.20.1`、`1.20.x`）。

## 用法

```bash
# 看清这堆 mod 是谁家的，并给出"该装什么"的结论
python crossloader.py scan "D:/mc/mods"

# 自动选加载器、安装、启动（默认只预演，加 --yes 才真执行）
python crossloader.py auto "D:/mc/mods" --game-dir "D:/mc"
python crossloader.py auto "D:/mc/mods" --game-dir "D:/mc" --yes

# 单独装某个加载器
python crossloader.py install fabric 1.20.1
python crossloader.py install forge 1.20.1
python crossloader.py install neoforge 1.21.1

# 启动已装实例（--dry-run 只打印命令，不启动）
python crossloader.py launch fabric-loader-0.20.1-1.20.1 --username Steve --dry-run

# 混装时按加载器拆到 mods-fabric / mods-forge / mods-neoforge
python crossloader.py split "D:/mc/mods" --yes

# 列出已安装的实例
python crossloader.py list
```

`auto` 的决策规则：目录里只有一种加载器体系时直接用；混装时拒绝执行并提示先 `split`（除非用 `--loader` 明确指定跑哪个）；MC 版本取所有模组版本约束交集里最靠后的那个。

## 安装方式：全部走官方途径

不手搓 installer，避免自己猜错格式：

- **Fabric / Quilt**：官方 meta API 直接返回一份 profile json，落盘即可
- **Forge / NeoForge**：下载官方 installer jar，用 `--installClient` 跑一遍
- **原版**：从 Mojang 版本清单拉 version json 与客户端 jar

## 启动参数组装

三家的 installer 都会在 `versions/<id>/<id>.json` 留一份带 `inheritsFrom` 的增量描述。启动时要做这些还原：

- **继承链合并**：`inheritsFrom` 可能多层，libraries 按 maven 坐标 `group:artifact` 去重，子版本覆盖父版本
- **arguments 是追加而非覆盖**：Fabric 的 profile 里 `game` 数组是空的，若当成覆盖处理会丢掉 `--username`、`--uuid` 等全部原版参数
- **module path 分隔符**：Forge 的 `--module-path` 在模板里是硬编码的 `:`，Windows 上要换成 `;`，且必须在替换占位符**之前**按 `:` 切分——否则 `C:\` 盘符里的冒号会被误切
- **natives**：1.19 之前走 `classifiers`，之后走独立 classifier jar，两种都解压到 `natives/` 并排除 `META-INF/`。26.x 的 `-Djava.library.path` 指向 `${natives_directory}/java`（还有 `/jna`、`/lwjgl`、`/netty`），解压位置要跟着 jvm 参数里的后缀走，1.18 及更早没有后缀
- **规则求值**：`{"rules":[{"os":{"name":"osx"}}]}` 这类平台条件按当前 OS 过滤。26.x 还会用 `os.versionRange`（`{min,max}`）配合系统版本号做互斥判断——漏掉它会让 ZGC 和 G1 的参数同时进命令行，JVM 直接报 `Multiple garbage collectors selected`（真启动时踩到过）
- **`default-user-jvm`**：26.x 新增的键，元素是 `{"value":[...]}` 的包裹形式，必须合并进 jvm 参数，且判断"已有 `-Xmx`"时要能解析这种 dict，否则补的默认内存会盖掉官方推荐值
- **子进程输出不能继承 stdout**：MC 会一直往 stdout 打日志。父进程若用管道又不读，或者父进程先退出，管道写满后日志线程就卡在 `write()`，而它此刻握着 log4j 的输出锁——所有想打日志的线程（含 Render thread）一起冻住。现象极具迷惑性：**窗口已经出现、CPU 却一动不动、`latest.log` 停在半路**。所以启动器把子进程 stdout/stderr 统一重定向到 `logs/launcher-stdout.log`

## 文件结构

```
crossloader.py          命令行入口，5 个子命令
mcx/
  meta.py               jar 元数据解析（四套格式）
  mavenver.py           两套版本约束语法求值
  scan.py               归属分组、混装/重复/缺失依赖检查、MC 版本交集
  install.py            Fabric/Quilt/Forge/NeoForge/原版的安装与库下载
  launch.py             version json 合并、classpath、参数替换、启动
selftest.py             48 项自测，不联网
```

## 自测

```bash
python selftest.py
```

它会现场造出四种格式的 jar 和假的 `.minecraft` 目录，验证归属判定、版本求值、继承合并、module path 修复、natives 解压、GC 规则互斥、缺失检测。当前 48 项全通过。

## 已知限制

- **离线启动**：默认走离线 UUID（`OfflinePlayer:<name>` 做 MD5，和原版启动器同算法）。正版登录需要另外接 Microsoft OAuth，本工具没做。
- **资源文件（assets）**：首次启动需要约 300 MB 的 `assets/objects`，体积大，不放进自动流程。可调用 `install.fetch_assets()` 单独拉。
- **OptiFine**：它属于"改造过核心的 Forge 模组"，元数据不标准，识别可能落在 legacy/unknown 上。
- **1.13 之前的 Forge**：`--installClient` 的 installer CLI 行为有差异，未逐一验证。
- **Java 版本**：26.x 的 version json 要求 Java 25（`javaVersion.majorVersion`），本工具不校验也不自动找 JDK，直接用 `--java` 指定的那个。实测系统 Java 26 能启动 26.3（ZGC 参数在 JDK 26 下正常），但跨大版本组合没逐个验证。
