# 分模块编译。每个模块独立成一层命名空间，编译时只能看到它允许看到的前置模块。
# 最后把两个 Fabric 演示模组打成 jar，供桥接实验读取真实元数据。
param(
    [string]$McDir     = $(if ($env:MCBRIDGE_MC_DIR)     { $env:MCBRIDGE_MC_DIR }     else { 'E:\Minecraft\.minecraft' }),
    [string]$McVersion = $(if ($env:MCBRIDGE_MC_VERSION) { $env:MCBRIDGE_MC_VERSION } else { '26.3' }),
    [string]$JdkBin    = $(if ($env:MCBRIDGE_JDK_BIN)    { $env:MCBRIDGE_JDK_BIN }    else { 'E:\java26\bin' }),
    [string]$Python    = $(if ($env:MCBRIDGE_PYTHON)     { $env:MCBRIDGE_PYTHON }     else { 'python' }),
    # 构建后是否把 agent/stubs 复制到 $McDir\mcbridge（游戏目录的稳定路径）
    [switch]$SkipDeploy
)
$ErrorActionPreference = "Stop"

$env:PATH = "$JdkBin;$env:PATH"

$root = $PSScriptRoot
$out = Join-Path $root "out"
$libs = Join-Path $McDir "libraries"
# hello 模组要在编译期看见真实的 Minecraft 类，所以拿游戏 jar 当 classpath
$mcJar = Join-Path $McDir "versions\$McVersion\$McVersion.jar"
# Registry 的接口签名引用了 com.mojang.serialization，得把 datafixerupper 也带上
$dfuJar = Join-Path $libs "com\mojang\datafixerupper\10.0.21\datafixerupper-10.0.21.jar"
# Component 实现了 brigadier 的 Message 接口，用 Component.literal 就得在编译期看见它
$brigJar = Join-Path $libs "com\mojang\brigadier\1.3.11\brigadier-1.3.11.jar"
# 26.3 的部分返回值带 @Nullable（org.jspecify.annotations），javac 读签名时要求这个注解类在场
$jspecifyJar = Join-Path $libs "org\jspecify\jspecify\1.0.0\jspecify-1.0.0.jar"
# 注解解析会顺带把字段签名里的 fastutil 类型也拉进来
$fastutilJar = Join-Path $libs "it\unimi\dsi\fastutil\8.5.18\fastutil-8.5.18.jar"
# StateDefinition.getPossibleStates() 返回 Guava 的 ImmutableList，遍历它就得在编译期看见 Guava
$guavaJar = Join-Path $libs "com\google\guava\guava\33.6.0-jre\guava-33.6.0-jre.jar"
# 真实 SpongePowered Mixin：agent 需要编译/运行在它上面。26.3 的 libraries 里
# 用的是 Fabric 的 sponge-mixin 0.17.5 + Mixin 0.8.7。
$mixinJar = Join-Path $libs "net\fabricmc\sponge-mixin\0.17.5+mixin.0.8.7\sponge-mixin-0.17.5+mixin.0.8.7.jar"
$mixinExtrasJar = Join-Path $libs "io\github\llamalad7\mixinextras-fabric\0.5.4\mixinextras-fabric-0.5.4.jar"
# Fabric Loader 作为 child loader 嵌入 meta host；编译 adapter 时需要它的真实 API。
$fabricLoaderJar = Join-Path $libs "net\fabricmc\fabric-loader\0.20.1\fabric-loader-0.20.1.jar"
$asmVersion = "9.10.1"
$asmJars = @(
    (Join-Path $libs "org\ow2\asm\asm\$asmVersion\asm-$asmVersion.jar"),
    (Join-Path $libs "org\ow2\asm\asm-tree\$asmVersion\asm-tree-$asmVersion.jar"),
    (Join-Path $libs "org\ow2\asm\asm-commons\$asmVersion\asm-commons-$asmVersion.jar"),
    (Join-Path $libs "org\ow2\asm\asm-util\$asmVersion\asm-util-$asmVersion.jar"),
    (Join-Path $libs "org\ow2\asm\asm-analysis\$asmVersion\asm-analysis-$asmVersion.jar")
)
# FML 12.0.17 与 parser 依赖单独放在 lib/neoforge，adapter 只由 child loader 使用。
$neoLib = Join-Path $root "lib\neoforge"
$neoLoaderJar = Join-Path $neoLib "loader-12.0.17.jar"
$neoParserJars = @(
    (Join-Path $neoLib "core-3.9.0.jar"),
    (Join-Path $neoLib "toml-3.9.0.jar"),
    (Join-Path $neoLib "maven-artifact-3.10.0.jar"),
    (Join-Path $neoLib "plexus-utils-3.5.1.jar"),
    (Join-Path $neoLib "accesstransformers-11.0.2.jar"),
    (Join-Path $neoLib "at-parser-11.0.2.jar"),
    (Join-Path $neoLib "srgutils-1.0.10.jar")
)
$neoFmlCompileCp = @($neoLoaderJar) + $neoParserJars + $asmJars + @(
    (Join-Path $libs "com\mojang\logging\1.2.7\logging-1.2.7.jar"),
    (Join-Path $libs "org\slf4j\slf4j-api\2.0.16\slf4j-api-2.0.16.jar"),
    (Join-Path $libs "org\apache\logging\log4j\log4j-api\2.26.0\log4j-api-2.26.0.jar"),
    (Join-Path $libs "com\google\guava\guava\33.6.0-jre\guava-33.6.0-jre.jar"),
    (Join-Path $libs "org\jspecify\jspecify\1.0.0\jspecify-1.0.0.jar")
)

# Windows 上 Remove-Item 偶尔会报"目录不是空的"（资源管理器/索引器还握着句柄），
# 但 .NET 的递归删除能成功；两者都失败时才真的报错。
if (Test-Path $out) {
    try {
        [System.IO.Directory]::Delete($out, $true)
    } catch {
        Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
    }
    if (Test-Path $out) {
        # 这台机器的文件系统过滤驱动偶尔会让"删除成功"变成 no-op（文件还在原地），
        # 但重命名是可用的。把旧的编译产物挪开，而不是卡死整个构建。
        $stale = Join-Path $root ("out-stale-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
        Move-Item -LiteralPath $out -Destination $stale -Force
        Write-Output "out 删不掉，已改名到 $stale"
    }
}
New-Item -ItemType Directory -Force -Path $out | Out-Null

$modules = @(
    @{ Name = "shared";     Cp = @() },
    @{ Name = "loaderA";    Cp = @("shared") },
    @{ Name = "loaderB";    Cp = @("shared") },
    @{ Name = "loaderC";    Cp = @("shared") },
    @{ Name = "moda";       Cp = @("shared") },
    @{ Name = "modb";       Cp = @("shared") },
    @{ Name = "modc";       Cp = @("shared") },
    @{ Name = "modfabric";  Cp = @("shared") },
    @{ Name = "modfabric2"; Cp = @("shared") },
    # 映射桥接：转换器实现依赖 shared 的 ClassTransformer 接口
    @{ Name = "bridgemap";  Cp = @("shared") },
    # Mixin 模拟：依赖 bridgemap 的 ClassFile 替换常量，用来体现"注入是否生效"
    @{ Name = "mixinsim";   Cp = @("shared", "bridgemap") },
    # 宿主生命周期：构造 → onInitialize → 注册窗口 → freeze → 收尾
    @{ Name = "hostevent";  Cp = @("shared") },
    # 注册桥：Fabric 的 register 先被收下，等窗口开了再灌进宿主注册表
    @{ Name = "regbridge";  Cp = @("shared", "hostevent") },
    # 三个专门用来测生命周期的 Fabric 模组
    @{ Name = "modlife";    Cp = @("shared", "regbridge") },
    # 拿真实 Minecraft 的 class 压 ClassFile，不参与 driver
    @{ Name = "realprobe";  Cp = @("shared", "bridgemap") },
    # 离线验注入：对 Bootstrap.class 注完立刻 defineClass，不用起游戏
    @{ Name = "bootprobe";  Cp = @("shared", "bridgemap") },
    # -javaagent：靠 bridgemap 的 ClassFile 在真实启动时改 Main，并顺手加载 mods
    @{ Name = "meta";        Cp = @() },
    @{ Name = "agent";      Cp = @("bridgemap", "meta", $mixinJar, $mixinExtrasJar, $mcJar) + $asmJars },
    # Fabric host 模式的最小 javaagent：不能依赖 ASM/Mixin，否则 JVM 把它追加到
    # system classpath 后，Fabric 的 LoaderUtil.verifyClasspath 会报 duplicate ASM。
    @{ Name = "fabricbootstrap"; Cp = @() },
    # 独立 guest transformer：带自己的 ASM，由 fabricbootstrap 用 child loader 挂入，
    # 不进入 Fabric 的 system classpath。
    @{ Name = "fabricguest"; Cp = $asmJars },
    # Fabric Loader adapter：只由 meta host 的 child loader 加载，因此可以
    # 直接链接 Fabric Loader 0.20.1 的内部 API，而不会污染 system classpath。
    @{ Name = "fabricadapter"; Cp = @("meta", $fabricLoaderJar) + $asmJars },
    # Phase 1 entrypoint 测试模组：只依赖 fabric-loader 的 ModInitializer，
    # 用来证明 EntrypointStorage 确实把类交给 GameClassLoader。
    @{ Name = "metatest";   Cp = @($fabricLoaderJar) },
    # NeoForge FML metadata adapter：只由 meta host 的 child loader 加载。
    @{ Name = "neoforgeadapter"; Cp = @("meta") + $neoFmlCompileCp },
    # 真 Mixin / Forge @Mod 的编译期注解桩：先编译，后面的模组才能拿它当 classpath
    @{ Name = "mixinstub";  Cp = @() },
    # Forge / NeoForge 运行期最小 API 桩：@Mod 构造器注入、事件总线、FML 环境
    @{ Name = "forgeapi";   Cp = @("mixinstub", $mcJar, $dfuJar, $brigJar, "E:\Minecraft\.minecraft\libraries\org\apache\maven\maven-artifact\3.10.0\maven-artifact-3.10.0.jar") },
    # Fabric API 的最小运行期桩：由 system loader 加载，能看见 Minecraft 的类。
    # 社区模组缺 Fabric API 时，先让它的入口/注册走通，再谈行为兼容。
    @{ Name = "fabricapi";  Cp = @("mixinstub", $mcJar, $dfuJar, $jspecifyJar, $fastutilJar, $guavaJar) },
    # 一个真模组：编译期拿 26.3 的 jar 当 classpath，运行时由 agent 加载
    @{ Name = "hello";      Cp = @($mcJar, $dfuJar, $brigJar, $jspecifyJar, $fastutilJar, $guavaJar) },
    # 同一个加载器还要吃 Forge 风格元数据（META-INF/mods.toml）
    # Forge 风格 + @Mod 注解入口（toml 里没有 entrypoint，靠注解找类）
    @{ Name = "forgeish";   Cp = @($mcJar, $dfuJar, "mixinstub") },
    # NeoForge 1.21+ 的清单文件名（META-INF/neoforge.mods.toml），同一套解析
    @{ Name = "neoforgeish"; Cp = @($mcJar, $dfuJar) },
    # 能力系统探针：注册 ItemCapability 再查询，验证 RegisterCapabilitiesEvent 与 getCapability
    @{ Name = "capneo"; Cp = @($mcJar, $dfuJar, "forgeapi") },
    # FML 模块层探针：调 ModList.get() / FMLLoader.getLoadingModList()
    @{ Name = "fmlprobe"; Cp = @($mcJar, $dfuJar, "forgeapi", "E:\Minecraft\.minecraft\libraries\org\apache\maven\maven-artifact\3.10.0\maven-artifact-3.10.0.jar") },
    # attachment 持久化探针：编译期要看得见 fabric-api 的 attachment 与生命周期 API
    @{ Name = "attachprobe"; Cp = @($mcJar, $dfuJar, "E:\Minecraft\.minecraft\libraries\it\unimi\dsi\fastutil\8.5.9\fastutil-8.5.9.jar", "E:\Minecraft\.minecraft\libraries\org\jspecify\jspecify\1.0.1\jspecify-1.0.1.jar", "E:\Minecraft\.minecraft\libraries\net\fabricmc\fabric-loader\0.20.1\fabric-loader-0.20.1.jar", "E:\Minecraft\.minecraft\fabric-api-libs\*") },
    # net.fabricmc 的桩：让"标准写法"的 Fabric 模组编译得起来
    @{ Name = "fabricstub"; Cp = @() },
    # 标准写法模组：实现 ModInitializer，运行时还会问 FabricLoader，
    # 现在自己也要真注册物品，所以编译期得看见 Minecraft
    @{ Name = "standard";   Cp = @("fabricstub", $mcJar, $dfuJar) },
    # 编译期的 intermediary 假类，只给 intermod 当 classpath，运行时绝不加载
    @{ Name = "interstub";  Cp = @() },
    @{ Name = "intermod";   Cp = @("interstub") },
    # 按真 Mixin 写法写的演示模组：mixins.json + 注解，不写 mcbridge 的私有声明
    @{ Name = "mixinmod";   Cp = @("mixinstub", "fabricapi", $mcJar, $dfuJar) },
    # 三方共用探针：同一个 @Mixin 同时写进 Fabric/Neo 元数据，三个运行时都跑同一段 tick 代码
    @{ Name = "phase4probe"; Cp = @("mixinstub", $mcJar, $dfuJar) },
    # jar-in-jar：库里一个类，模组入口只引用它，验证 "jars" 解包进 classpath
    @{ Name = "nestedlib";  Cp = @() },
    @{ Name = "nestedmod";  Cp = @("nestedlib") },
    # Forge 侧的内层 jar：清单在 META-INF/jarjar/metadata.json，入口同样只引用库里的类
    @{ Name = "forgenested"; Cp = @("nestedlib") },
    # 宿主这一侧的真类（official 名字）
    @{ Name = "hostmc";     Cp = @() },
    @{ Name = "driver";     Cp = @() }
)

foreach ($m in $modules) {
    $src = Join-Path $root "src\$($m.Name)"
    $dst = Join-Path $out $m.Name
    New-Item -ItemType Directory -Force -Path $dst | Out-Null

    $files = @(Get-ChildItem -Recurse -Path $src -Filter "*.java" -ErrorAction SilentlyContinue |
        ForEach-Object { $_.FullName })
    if ($files.Count -eq 0) { continue }

    $javacArgs = @("-J-Xms16m", "-J-Xmx64m", "-J-XX:+UseSerialGC", "--release", "17", "-encoding", "UTF-8", "-d", $dst)
    if ($m.Cp.Count -gt 0) {
        # Cp 里写盘符开头的绝对路径就原样用，否则当成 out 下的模块名
        $cp = ($m.Cp | ForEach-Object {
            if ($_ -match '^[A-Za-z]:') { $_ } else { Join-Path $out $_ }
        }) -join ";"
        $javacArgs += @("-cp", $cp)
    }
    $javacArgs += $files

    & javac @javacArgs
    if ($LASTEXITCODE -ne 0) { throw "编译失败: $($m.Name)" }
    Write-Host "  编译 $($m.Name)  ->  out/$($m.Name)"
    Start-Sleep -Milliseconds 400
}

# 打成 jar，让桥接实验面对真实的 jar 包结构而不是散落的 .class
$jars = Join-Path $out "jars"
New-Item -ItemType Directory -Force -Path $jars | Out-Null
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "modfabric") (Join-Path $root "src\modfabric\res") `
    (Join-Path $jars "fabric-demo-1.0.3.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "modfabric2") (Join-Path $root "src\modfabric2\res") `
    (Join-Path $jars "fabric-clean-0.4.2.jar")

# 给 agent 真加载的模组
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "hello") (Join-Path $root "src\hello\res") `
    (Join-Path $jars "hello-1.0.0.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "forgeish") (Join-Path $root "src\forgeish\res") `
    (Join-Path $jars "forgeish-1.0.0.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "standard") (Join-Path $root "src\standard\res") `
    (Join-Path $jars "standard-1.0.0.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "capneo") (Join-Path $root "src\capneo\res") `
    (Join-Path $jars "capneo-1.0.0.jar")
# FML 模块层探针：读 ModList / FMLLoader，验证模组清单是不是真的
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "fmlprobe") (Join-Path $root "src\fmlprobe\res") `
    (Join-Path $jars "fmlprobe-1.0.0.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "attachprobe") (Join-Path $root "src\attachprobe\res") `
    (Join-Path $jars "attachprobe-1.0.0.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "neoforgeish") (Join-Path $root "src\neoforgeish\res") `
    (Join-Path $jars "neoforgeish-1.0.0.jar")
# 真 Mixin 演示模组：fabric.mod.json 里 "mixins" 指到 mixins.json，类里是 @Mixin/@Inject
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "mixinmod") (Join-Path $root "src\mixinmod\res") `
    (Join-Path $jars "mixinmod-0.2.0.jar")
# 三方共用 tick/registry 探针（Fabric + Neo 双元数据，meta 只把它交给 Neo）
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "phase4probe") (Join-Path $root "src\phase4probe\res") `
    (Join-Path $jars "phase4probe-1.0.0.jar")
# jar-in-jar 演示：库单独一份 jar，再原样塞进模组的 META-INF/jars/nested-lib.jar
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "nestedlib") "-" (Join-Path $jars "nested-lib.jar")
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "nestedmod") (Join-Path $root "src\nestedmod\res") `
    (Join-Path $jars "nestedmod-1.0.0.jar") `
    (Join-Path $jars "nested-lib.jar") "META-INF/jars/nested-lib.jar"
& $Python (Join-Path $root "pack.py") `
    (Join-Path $out "forgenested") (Join-Path $root "src\forgenested\res") `
    (Join-Path $jars "forgenested-1.0.0.jar") `
    (Join-Path $jars "nested-lib.jar") "META-INF/jarjar/nested-lib.jar"

# 映射表跟着构建产物落盘，驱动从 out 目录读它（而不是硬编码在源码里）
Copy-Item (Join-Path $root "src\bridgemap\res\intermediary.tiny") `
    (Join-Path $out "intermediary.tiny") -Force

# -javaagent 用的 jar：带 Premain-Class，里面塞 agent 和 bridgemap 两组 class，
# 再把真实 Mixin / ASM / MixinExtras 合并进去，避免运行时还要额外拼 classpath。
# maven-artifact 只为一件事：IModInfo.getVersion() 的返回类型 ArtifactVersion。
# 游戏运行时的 classpath 里没有它（FML 自己的模块层才带），所以跟 agent 一起打进去。
$mavenArtifactJar = Join-Path $neoLib "maven-artifact-3.10.0.jar"
$agentDeps = (@($mixinJar, $mixinExtrasJar, $mavenArtifactJar) + $asmJars) -join ";"
& $Python (Join-Path $root "pack_agent.py") $root (Join-Path $jars "mcbridge-agent.jar") $agentDeps

# Meta 模式：真实 Fabric Loader 会从 mods 加载 fabric-api。若 agent 里再带
# fabricapi/forgeapi 桩，system loader 会先返回桩类，真实 API 的字段/方法
# （如 PlayerBlockBreakEvents.CANCELED）就永远看不到。
$env:MCBRIDGE_PACK_META = "1"
& $Python (Join-Path $root "pack_agent.py") $root (Join-Path $jars "mcbridge-agent-meta.jar") $agentDeps
Remove-Item Env:MCBRIDGE_PACK_META -ErrorAction SilentlyContinue

# Fabric host 模式用的独立最小 agent。它只有 premain，没有 ASM/Mixin/stub，
# 因此不会和 Fabric Loader 自带的 ASM/Mixin 在 classpath 上冲突。
$fabricBootstrapDir = Join-Path $out "fabricbootstrap"
$fabricBootstrapJar = Join-Path $jars "mcbridge-fabric-bootstrap.jar"
$fabricBootstrapMf = Join-Path $out "fabric-bootstrap.mf"
@(
    "Manifest-Version: 1.0",
    "Premain-Class: mcbridge.fabricbootstrap.FabricBootstrapAgent",
    ""
) | Set-Content -LiteralPath $fabricBootstrapMf -Encoding ascii
& jar cfm $fabricBootstrapJar $fabricBootstrapMf -C $fabricBootstrapDir .
if ($LASTEXITCODE -ne 0) { throw "打包失败: mcbridge-fabric-bootstrap.jar" }

# guest transformer 独立成 jar，自己带 ASM，由 bootstrap 用 child loader 挂入。
$fabricGuestJar = Join-Path $jars "mcbridge-fabric-guest.jar"
& $Python (Join-Path $root "pack_fabric_guest.py") `
    (Join-Path $out "fabricguest") $fabricGuestJar ($asmJars -join ";")
if ($LASTEXITCODE -ne 0) { throw "打包失败: mcbridge-fabric-guest.jar" }

# meta host + Fabric adapter：adapter jar 不含 Fabric Loader 自身，child loader
# 只把 fabric-loader jar 和这个 jar 放在一起，避免 shaded ASM 进入 system。
$metaJar = Join-Path $jars "mcbridge-meta.jar"
& jar cf $metaJar -C (Join-Path $out "meta") .
if ($LASTEXITCODE -ne 0) { throw "打包失败: mcbridge-meta.jar" }
$fabricAdapterJar = Join-Path $jars "mcbridge-fabric-adapter.jar"
& jar cf $fabricAdapterJar -C (Join-Path $out "fabricadapter") .
if ($LASTEXITCODE -ne 0) { throw "打包失败: mcbridge-fabric-adapter.jar" }
$metaTestJar = Join-Path $jars "meta-entrypoint-test.jar"
& jar cf $metaTestJar -C (Join-Path $out "metatest") . -C (Join-Path $root "src\metatest\resources") .
if ($LASTEXITCODE -ne 0) { throw "打包失败: meta-entrypoint-test.jar" }
$neoAdapterJar = Join-Path $jars "mcbridge-neoforge-adapter.jar"
& jar cf $neoAdapterJar -C (Join-Path $out "neoforgeadapter") .
if ($LASTEXITCODE -ne 0) { throw "打包失败: mcbridge-neoforge-adapter.jar" }

# 顺手同步一份到游戏目录下的固定位置：启动器/JVM 参数指向那里，
# 这样重新构建不会把正在被引用的路径删掉（out 目录每次构建都会清空）。
if (-not $SkipDeploy) {
    $stable = Join-Path $McDir "mcbridge"
    New-Item -ItemType Directory -Force -Path $stable | Out-Null
    Copy-Item (Join-Path $jars "mcbridge-agent.jar") (Join-Path $stable "mcbridge-agent.jar") -Force
    # Fabric host 配置使用这个最小 agent，不能使用包含 shaded ASM 的完整 agent。
    Copy-Item (Join-Path $jars "mcbridge-fabric-bootstrap.jar") (Join-Path $stable "mcbridge-fabric-bootstrap.jar") -Force
    # guest transformer 与 bootstrap 必须同目录；bootstrap 按自己的位置找它。
    Copy-Item (Join-Path $jars "mcbridge-fabric-guest.jar") (Join-Path $stable "mcbridge-fabric-guest.jar") -Force
    Copy-Item (Join-Path $jars "mcbridge-meta.jar") (Join-Path $stable "mcbridge-meta.jar") -Force
    Copy-Item (Join-Path $jars "mcbridge-fabric-adapter.jar") (Join-Path $stable "mcbridge-fabric-adapter.jar") -Force
    # stub jar 必须跟 agent 同目录：premain 会按 agent jar 的位置去找它（同目录、同名约定）。
    Copy-Item (Join-Path $jars "mcbridge-stubs.jar") (Join-Path $stable "mcbridge-stubs.jar") -Force
    Write-Host "agent + stubs 已同步到 $stable"
}

Write-Host "构建完成"


