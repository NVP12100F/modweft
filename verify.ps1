# 一条命令验收：构建 → 装模组 → 启动真实 26.3 → 逐条核对断言。
#
# 为什么要有这个脚本：这套东西的"成功"不是靠肉眼，而是靠 latest.log /
# launcher-stdout.log 里那几句话。把它们写成断言，回归才有抓手。
#
# 用法：pwsh -NoProfile -File .\verify.ps1
# 返回码 0 = 全过。

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'config.ps1')

$root = $PSScriptRoot
$jars = Join-Path $root "out\jars"
$mods = Join-Path $McDir "mods"
$logs = Join-Path $McDir "logs"
$stdout = Join-Path $logs "launcher-stdout.log"
$launcher = $Launcher
$agent = Join-Path $jars "mcbridge-agent.jar"
$modJars = @("hello-1.0.0.jar", "forgeish-1.0.0.jar", "standard-1.0.0.jar", "neoforgeish-1.0.0.jar", "mixinmod-0.2.0.jar", "nestedmod-1.0.0.jar", "forgenested-1.0.0.jar")

function Stop-Minecraft {
    # 无窗口的那次（自动验收）MainWindowTitle 为空，只按标题杀会漏；
    # 统一按命令行里带 <版本>.jar 来认。
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object { $_.CommandLine -like "*$McVersion.jar*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Milliseconds 800
}

Write-Output "== 1/4 关掉在跑的游戏 =="
Stop-Minecraft

Write-Output "== 2/4 构建 =="
& pwsh -NoProfile -File (Join-Path $root "build.ps1") -McDir $McDir -McVersion $McVersion -JdkBin $JdkBin -Python $Python | Select-Object -Last 2
if ($LASTEXITCODE -ne 0) {
    Write-Output "[失败] 构建没通过（exit=$LASTEXITCODE），不拿旧 jar 冒充结果"
    exit 1
}

Write-Output "== 3/4 装模组 =="
foreach ($j in $modJars) {
    Copy-Item (Join-Path $jars $j) $mods -Force
}
Get-ChildItem $mods -Filter *.jar | Select-Object Name, Length | Format-Table | Out-String | Write-Output

# 这台机器的文件系统上 Delete 会静默失败（文件仍在），所以不能靠"删日志"，
# 必须原地清空；清完再核对长度，否则会拿上一次运行的内容冒充这一次。
foreach ($logFile in @($stdout, (Join-Path $logs "latest.log"))) {
    if (Test-Path $logFile) {
        Clear-Content -LiteralPath $logFile -Force
        if ((Get-Item -LiteralPath $logFile).Length -ne 0) {
            Write-Output "[失败] 清空日志失败：$logFile"
            exit 1
        }
    }
}

Write-Output "== 4/4 启动 $McVersion（最多等 180 秒进主菜单）=="
$proc = Start-Process -FilePath $Python -NoNewWindow -PassThru -WorkingDirectory (Split-Path $launcher -Parent) `
    -ArgumentList @(
        "crossloader.py", "launch", $McVersion,
        "--game-dir", $McDir,
        "--username", "CrossLoader",
        "--java", (Join-Path $JdkBin "java.exe"),
        "--jvm-arg=-javaagent:$agent=$mods",
        "--jvm-arg=-Dmcbridge.gameDir=$McDir"
    )

$deadline = (Get-Date).AddSeconds(180)
$ready = $false
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    if (-not (Test-Path $stdout)) { continue }
    # 注意：crossloader 把 java 拉起来之后自己就退了，所以不能拿 $proc.HasExited
    # 当"游戏结束"的判据 —— 那会立刻跳出循环，然后在日志还没写出来时就断言。
    if (Select-String -Path $stdout -Pattern "Sound engine started" -Quiet) {
        $ready = $true
        break
    }
}

if (-not $ready) {
    Write-Output "警告：180 秒内没等到主菜单，下面的断言很可能失败"
}

if ($ready -and (Test-Path $stdout)) {
    # 主菜单"Sound engine started"之后 TitleScreen 还要一两秒才构造。
    # 真 Mixin 的 TitleScreen 钩子就在它的 init 里，等不到就会把"跑在注入之前"
    # 误判成"注入没生效"。这里等钩子自己打出证据，最多 20 秒。
    $titleDeadline = (Get-Date).AddSeconds(20)
    while ((Get-Date) -lt $titleDeadline) {
        if (Select-String -Path $stdout -Pattern 'real @Mixin fired: TitleScreen#init HEAD' -Quiet) { break }
        Start-Sleep -Milliseconds 500
    }
}

if (-not (Test-Path $stdout)) {
    Write-Output "没有 launcher-stdout.log，启动失败"
    exit 1
}

$checks = @(
    @{ Name = "七个 jar 都被扫到";     Pattern = "scanned 7 jar\(s\), 7 mod\(s\), 0 problem" },
    @{ Name = "Forge 清单被认";           Pattern = "loaded forgeish \(mods.toml, @Mod" },
    @{ Name = "Forge @Mod 构造器跑了";    Pattern = "forgeish @Mod constructor finished" },
    @{ Name = "NeoForge 清单被认";        Pattern = "loaded neoforgeish \(neoforge.mods.toml\)" },
    @{ Name = "Fabric 清单被认";          Pattern = "loaded hello from hello-1.0.0.jar" },
    @{ Name = "依赖顺序生效";             Pattern = "order: neoforgeish  \(after \[standard\]\)" },
    @{ Name = "注册窗口推迟生效";         Pattern = "init deferred to registry window" },
    @{ Name = "Forge 风格模组注册物品";   Pattern = "registered -> forgeish:gold_item" },
    @{ Name = "NeoForge 风格模组注册物品"; Pattern = "registered -> neoforgeish:emerald_item" },
    @{ Name = "标准写法模组注册物品";     Pattern = "registered -> standard:star_item" },
    @{ Name = "mixin 注册物品";           Pattern = "registered item -> hello:test_item" },
    @{ Name = "创造标签页注册";           Pattern = "creative tab registered -> hello:tab containsKey\? true" },
    @{ Name = "资源包被挂进资源栈";       Pattern = "Reloading ResourceManager: .*mcbridge_mods" },
    @{ Name = "贴图可读";                 Pattern = "texture  hello:textures/item/init_item\.png -> true" },
    @{ Name = "模型可读";                 Pattern = "model    hello:models/item/init_item\.json -> true" },
    @{ Name = "方块注册（方块+物品两半）"; Pattern = "registered block -> hello:init_block BLOCK\? true ITEM\? true" },
    @{ Name = "方块资源三件套可读";       Pattern = "block    hello:blockstates/init_block\.json -> true / model true / texture true" },
    @{ Name = "模组物品共 6 个";          Pattern = "items from mods = 6 " },
    @{ Name = "方块物品进了物品表";       Pattern = "items from mods = 6 -> .*hello:init_block" },
    @{ Name = "英文名解析";               Pattern = "item\.forgeish\.gold_item -> true" },
    @{ Name = "中文名解析";               Pattern = "item\.forgeish\.gold_item -> true \(金物品\)" },
    @{ Name = "方块名解析";               Pattern = "block\.hello\.init_block -> true" },
    @{ Name = "数据包掉落表可读";         Pattern = "datapack loot_table hello:loot_table/blocks/init_block\.json -> true" },
    # ---- 真 Mixin（mixins.json + @Mixin/@Inject/@At）----
    @{ Name = "真 @Mixin 类被发现";       Pattern = '\[loader\] @Mixin HEAD net\.minecraft\.client\.Minecraft#run\(\)V -> example\.mixinmod\.mixin\.RunMixin#bridge\$onRunHead' },
    @{ Name = "只写方法名也能查到描述符"; Pattern = '-> example\.mixinmod\.mixin\.RunMixin#bridge\$onRunHeadByName' },
    @{ Name = "TAIL 注入点被认";          Pattern = '\[loader\] @Mixin TAIL net\.minecraft\.client\.Minecraft#run.*RunMixin#bridge\$onRunTail' },
    @{ Name = "CallbackInfo 处理方法被接受"; Pattern = 'RunMixin#bridge\$onRunHeadWithInfo \(CallbackInfo' },
    @{ Name = "CallbackInfo 处理真的跑了";   Pattern = "real @Mixin fired: Minecraft#run HEAD \(CallbackInfo form\)" },
    @{ Name = "cancel() 被 HEAD 桥接受";    Pattern = "cancel\(\) accepted" },
    @{ Name = "cancelable() 返回 0";       Pattern = "\[mixinmod\] probe target cancelable = 0" },
    @{ Name = "cancel 后 value 仍是 101";   Pattern = "\[mixinmod\] probe target value after cancel = 101" },
    @{ Name = "CallbackInfoReturnable 跑了";  Pattern = "\[mixinmod\] returnable HEAD, setReturnValue\(777\)" },
    @{ Name = "returnable() 返回 777";       Pattern = "\[mixinmod\] probe target returnable = 777" },
    @{ Name = "returnable 后 value 仍是 101";  Pattern = "\[mixinmod\] probe target value after returnable = 101" },
    @{ Name = "引用返回值走 checkcast";       Pattern = "\[mixinmod\] probe target returnableString = bridge" },
    @{ Name = "boolean 返回值走 Z 路径";      Pattern = "\[mixinmod\] probe target returnableBool = false" },
    @{ Name = "三种返回后 value 仍是 101";    Pattern = "\[mixinmod\] probe target value after returnables = 101" },
    @{ Name = "@Redirect(FIELD) 识别 putfield"; Pattern = "@Redirect\(FIELD\).*ProbeTarget#set.*write" },
    @{ Name = "putfield 改写 1 处";           Pattern = "redirected 1 field write\(s\)" },
    @{ Name = "写路径处理方法收到 5";          Pattern = "\[mixinmod\] @Redirect\(FIELD\) write value = 5" },
    @{ Name = "写路径真的改了字段";            Pattern = "\[mixinmod\] probe target value after set = 15" },
    @{ Name = "@Inject(FIELD) 登记到字段";     Pattern = "on field .*ProbeTarget\.value:I" },
    @{ Name = "FIELD 注入 before write";       Pattern = "\[mixinmod\] @Inject\(FIELD\) before write, value = 101" },
    @{ Name = "FIELD 注入 before read";        Pattern = "\[mixinmod\] @Inject\(FIELD\) before read, value = 15" },
    @{ Name = "@At(RETURN) 单 return 覆盖"; Pattern = "onRunReturnPoint @At\(RETURN\) covers 1 return" },
    @{ Name = "真 Mixin 被注入进字节码";  Pattern = '\[injected\] mixin:mixinmod:example\.mixinmod\.mixin\.RunMixin#bridge\$onRunHead@HEAD:run' },
    @{ Name = "真 Mixin 处理代码跑了";    Pattern = "\[mixinmod\] real @Mixin fired: Minecraft#run HEAD \(descriptor form\)" },
    @{ Name = "TitleScreen 名字形注入点"; Pattern = '\[loader\] @Mixin HEAD net\.minecraft\.client\.gui\.screens\.TitleScreen#init\(\)V -> example\.mixinmod\.mixin\.TitleMixin#bridge\$onTitleInitHead' },
    @{ Name = "TitleScreen TAIL 跑了";    Pattern = "\[mixinmod\] real @Mixin fired: TitleScreen#init TAIL" },
    @{ Name = "@Shadow 字段登记了";       Pattern = "ShadowMixin#beforeBump" },
    @{ Name = "@At(RETURN) 多 return 覆盖 3 条"; Pattern = "atPickReturn @At\(RETURN\) covers 3 return" },
    @{ Name = "@Shadow 读到 7";           Pattern = "\[mixinmod\] shadow read at HEAD = 7" },
    @{ Name = "@Shadow 写回后 101";       Pattern = "\[mixinmod\] probe target after bump = 101" },
    @{ Name = "RETURN 处读到 101";        Pattern = "\[mixinmod\] shadow read at RETURN = 101" },
    @{ Name = "read() 返回 101";          Pattern = "\[mixinmod\] probe target read = 101" },
    @{ Name = "@Redirect 登记了";         Pattern = "@Mixin @Redirect example\.mixinmod\.mixin\.ProbeTarget#composed" },
    @{ Name = "@Redirect 改了调用指令";   Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#composed" },
    @{ Name = "@Redirect 真的被调用";     Pattern = "\[mixinmod\] @Redirect intercepted read\(\)" },
    @{ Name = "composed() 返回 42";       Pattern = "\[mixinmod\] probe target composed = 42" },
    @{ Name = "@Redirect 带参登记";       Pattern = "ProbeTarget#sum\(\)I .* example\.mixinmod\.mixin\.ProbeTarget\.add\(II\)I -> .*redirectAdd \(args 2\)" },
    @{ Name = "@Redirect 带参改指令";     Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#sum" },
    @{ Name = "@Redirect 收到 3,4";       Pattern = "\[mixinmod\] @Redirect intercepted add\(3,4\)" },
    @{ Name = "sum() 返回 99";            Pattern = "\[mixinmod\] probe target sum = 99" },
    @{ Name = "静态 @Redirect 登记";      Pattern = "ProbeTarget#staticSum\(\)I .*\.mul\(II\)I -> .*redirectMul \(args 2\)" },
    @{ Name = "静态 @Redirect 改指令";    Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#staticSum .* \(static\)" },
    @{ Name = "静态 @Redirect 被调用";    Pattern = "\[mixinmod\] @Redirect intercepted static mul\(3,4\)" },
    @{ Name = "staticSum() 返回 77";      Pattern = "\[mixinmod\] probe target staticSum = 77" },
    @{ Name = "@At(INVOKE) 登记了";       Pattern = "before example\.mixinmod\.mixin\.ProbeTarget\.read\(\)I" },
    @{ Name = "@Inject 在调用前跑了";     Pattern = "\[mixinmod\] @Inject before read\(\) call" },
    @{ Name = "@At(INVOKE) ordinal 登记";  Pattern = "beforeSecondRead @At\(INVOKE\) ordinal=1" },
    @{ Name = "ordinal 只命中第二次";      Pattern = "\[mixinmod\] @Inject before second read\(\) call" },
    @{ Name = "twice() 返回 202";           Pattern = "\[mixinmod\] probe target twice = 202" },
    @{ Name = "@At(RETURN) ordinal 登记";   Pattern = "atPickThirdReturn @At\(RETURN\) ordinal=2" },
    @{ Name = "RETURN ordinal 命中第三条";  Pattern = "\[mixinmod\] pick third RETURN point" },
    @{ Name = "@ModifyArg 登记";             Pattern = "@ModifyArg example\.mixinmod\.mixin\.ProbeTarget#adjusted\(\)I.*add\(II\)I index=0" },
    @{ Name = "@ModifyArg 改指令";           Pattern = "\[agent\] modified arg 0 of 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#adjusted" },
    @{ Name = "@ModifyArg 收到 3";           Pattern = "\[mixinmod\] @ModifyArg saw first arg 3" },
    @{ Name = "adjusted() 返回 17";          Pattern = "\[mixinmod\] probe target adjusted = 17" },
    @{ Name = "静态 @ModifyArg 登记";        Pattern = "@ModifyArg example\.mixinmod\.mixin\.ProbeTarget#staticAdjusted\(\)I.*mul\(II\)I index=0" },
    @{ Name = "静态 @ModifyArg 改指令";      Pattern = "\[agent\] modified arg 0 of 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#staticAdjusted .* \(static\)" },
    @{ Name = "静态 @ModifyArg 收到 3";      Pattern = "\[mixinmod\] @ModifyArg static saw first arg 3" },
    @{ Name = "staticAdjusted() 返回 120";   Pattern = "\[mixinmod\] probe target staticAdjusted = 120" },
    @{ Name = "@Redirect(FIELD) 登记";       Pattern = "@Redirect\(FIELD\) example\.mixinmod\.mixin\.ProbeTarget#rawValue\(\)I.*ProbeTarget\.value:I.*redirectValueField" },
    @{ Name = "@Redirect(FIELD) 改指令";     Pattern = "\[agent\] redirected 1 field read\(s\) in example/mixinmod/mixin/ProbeTarget#rawValue" },
    @{ Name = "@Redirect(FIELD) 被调用";     Pattern = "\[mixinmod\] @Redirect\(FIELD\) read value" },
    @{ Name = "rawValue() 返回 555";         Pattern = "\[mixinmod\] probe target rawValue = 555" },
    @{ Name = "@Shadow 方法改写 4 个";       Pattern = "ShadowMixin rewrote 4 @Shadow method\(s\)" },
    @{ Name = "影子方法 plain() = 7";        Pattern = "\[mixinmod\] shadow method plain = 7" },
    @{ Name = "影子方法 plainAdd(4) = 5";    Pattern = "\[mixinmod\] shadow method plainAdd\(4\) = 5" },
    @{ Name = "static 影子 plainStatic = 11"; Pattern = "\[mixinmod\] shadow static plainStatic = 11" },
    @{ Name = "static 影子 plainStaticAdd(4) = 6"; Pattern = "\[mixinmod\] shadow static plainStaticAdd\(4\) = 6" },
    @{ Name = "pick(1) = 1";              Pattern = "probe target pick\(1\) = 1" },
    @{ Name = "pick(-1) = -1";            Pattern = "probe target pick\(-1\) = -1" },
    @{ Name = "pick(0) = 0";              Pattern = "probe target pick\(0\) = 0" },
    # ---- jar-in-jar（fabric.mod.json 的 "jars"）----
    @{ Name = "嵌套 jar 被解出来";        Pattern = 'nestedmod-1\.0\.0\.jar nested jars = 1' },
    @{ Name = "嵌套模组被加载";           Pattern = 'loaded nestedmod from nestedmod-1.0.0.jar' },
    @{ Name = "入口真的用到嵌套库";       Pattern = '\[nestedmod\] entrypoint, lib says: hello from nested jar' },
    # ---- Forge/NeoForge 的 jar-in-jar（META-INF/jarjar/metadata.json）----
    @{ Name = "Forge 内层 jar 被解出来";  Pattern = 'forgenested-1\.0\.0\.jar nested jars = 1' },
    @{ Name = "Forge 内层模组被加载";     Pattern = 'loaded forgenested \(mods\.toml\)' },
    @{ Name = "Forge 入口用到内层库";     Pattern = '\[forgenested\] entrypoint, lib says: hello from nested jar' },
    @{ Name = "加载报告落盘";             Pattern = '\[loader\] report -> .*mcbridge-report\.txt' },
    @{ Name = "进到主菜单";               Pattern = "Sound engine started" }
)

Write-Output ""
Write-Output "== 断言 =="
$fail = 0
foreach ($c in $checks) {
    if (Select-String -Path $stdout -Pattern $c.Pattern -Quiet) {
        Write-Output "  [通过] $($c.Name)"
    } else {
        Write-Output "  [失败] $($c.Name)   期望匹配: $($c.Pattern)"
        $fail++
    }
}

# pick() 有三条 return，三次调用合计应该恰好三次进 RETURN 钩子 ——
# 少于 3 说明漏了某条 return，多于 3 说明注入序列被重复执行。
$checksCount = $checks.Count + 4
$pickLog = Get-Content -Raw $stdout
$pickHits = ([regex]::Matches($pickLog, '\[mixinmod\] pick RETURN point')).Count
if ($pickHits -eq 3) {
    Write-Output "  [通过] pick() 三条 return 各触发一次（3/3）"
} else {
    Write-Output "  [失败] pick() RETURN 触发 $pickHits 次，期望 3 次"
    $fail++
}

# ordinal=1 只该在第二次 read() 前触发一次；两次都触发说明 ordinal 没生效。
$secondHits = ([regex]::Matches($pickLog, '\[mixinmod\] @Inject before second read\(\) call')).Count
if ($secondHits -eq 1) {
    Write-Output "  [通过] ordinal=1 只命中一次（1/1）"
} else {
    Write-Output "  [失败] ordinal=1 命中 $secondHits 次，期望 1 次"
    $fail++
}

# RETURN 的 ordinal=2 只该命中第三条 return（pick(0) 那次）。
$thirdHits = ([regex]::Matches($pickLog, '\[mixinmod\] pick third RETURN point')).Count
if ($thirdHits -eq 1) {
    Write-Output "  [通过] RETURN ordinal=2 只命中第三条（1/1）"
} else {
    Write-Output "  [失败] RETURN ordinal=2 命中 $thirdHits 次，期望 1 次"
    $fail++
}

# 报告是给人看的，不在 STDOUT 里 —— 直接读文件验内容。
$report = Join-Path $logs "mcbridge-report.txt"
$reportOk = $false
if (Test-Path $report) {
    $text = Get-Content -Raw $report
    $reportOk = ($text -match "mcbridge in-process loader report") -and
                ($text -match "mod mixinmod") -and
                ($text -match "mod forgenested") -and
                ($text -match "redirects:") -and
                ($text -match "modifyarg:") -and
                ($text -match "problems : none")
}
if ($reportOk) {
    Write-Output "  [通过] 加载报告内容完整（mixinmod / forgenested / problems none）"
} else {
    Write-Output "  [失败] 加载报告内容不完整：$report"
    $fail++
}

Write-Output ""
Write-Output "结果: $($checksCount - $fail) 项通过, $fail 项失败"

Stop-Minecraft
exit $fail



