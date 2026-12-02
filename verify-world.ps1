# 进世界验收：构建 → 装模组 → 启动真实 26.3 → 自己开一个测试世界 → 在服务器线程上断言。
#
# 和 verify.ps1 分开是因为这一条要多花半分钟生成世界、还会写存档；
# 主菜单那一档（资源/名字/图标）在 verify.ps1 里已经覆盖了。
#
# 用法：pwsh -NoProfile -File .\verify-world.ps1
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
$world = Join-Path $McDir "saves\bridge-world"
$shots = Join-Path $McDir "screenshots"
$modJars = @("hello-1.0.0.jar", "forgeish-1.0.0.jar", "standard-1.0.0.jar", "neoforgeish-1.0.0.jar", "mixinmod-0.2.0.jar", "nestedmod-1.0.0.jar", "forgenested-1.0.0.jar")

function Stop-Minecraft {
    # 不按窗口标题找：java 进程有可能没有主窗口标题。按命令行认更稳。
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*$McVersion.jar*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Milliseconds 800
}

Write-Output "== 1/5 关掉在跑的游戏 =="
Stop-Minecraft

Write-Output "== 2/5 构建 =="
& pwsh -NoProfile -File (Join-Path $root "build.ps1") -McDir $McDir -McVersion $McVersion -JdkBin $JdkBin -Python $Python | Select-Object -Last 2
if ($LASTEXITCODE -ne 0) {
    Write-Output "[失败] 构建没通过（exit=$LASTEXITCODE）"
    exit 1
}

Write-Output "== 3/5 装模组 =="
foreach ($j in $modJars) {
    Copy-Item (Join-Path $jars $j) $mods -Force
}

Write-Output "== 4/5 清掉旧测试世界和日志 =="
# 每次从零生成：既避免"要不要备份"的确认框，也保证掉落表是从数据包读的。
if (Test-Path $world) {
    try {
        [System.IO.Directory]::Delete($world, $true)
    } catch {
        Remove-Item -Recurse -Force $world -ErrorAction SilentlyContinue
    }
    if (Test-Path $world) {
        Move-Item -LiteralPath $world -Destination ($world + "-old-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
    }
}
foreach ($logFile in @($stdout, (Join-Path $logs "latest.log"))) {
    if (Test-Path $logFile) {
        Clear-Content -LiteralPath $logFile -Force
        if ((Get-Item -LiteralPath $logFile).Length -ne 0) {
            Write-Output "[失败] 清空日志失败：$logFile"
            exit 1
        }
    }
}
# 截图也清空：后面靠"目录里有新文件"来证明视觉取证真的跑过
if (Test-Path $shots) { Get-ChildItem $shots -Filter *.png | Remove-Item -Force -ErrorAction SilentlyContinue }
$runStart = Get-Date

Write-Output "== 5/5 启动 $McVersion 并开世界（最多等 300 秒）=="
Start-Process -FilePath $Python -NoNewWindow -WorkingDirectory (Split-Path $launcher -Parent) `
    -ArgumentList @(
        "crossloader.py", "launch", $McVersion,
        "--game-dir", $McDir,
        "--username", "CrossLoader",
        "--java", (Join-Path $JdkBin "java.exe"),
        "--jvm-arg=-javaagent:$agent=$mods",
        "--jvm-arg=-Dmcbridge.gameDir=$McDir",
        "--jvm-arg=-Dmcbridge.openworld=1",
        "--jvm-arg=-Dmcbridge.screenshot=1"
    ) | Out-Null

$deadline = (Get-Date).AddSeconds(300)
$ready = $false
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    if (-not (Test-Path $stdout)) { continue }
    if (Select-String -Path $stdout -Pattern "tab contents after world" -Quiet) {
        $ready = $true
        break
    }
}

if (-not $ready) {
    Write-Output "警告：300 秒内没等到世界加载完，下面的断言很可能失败"
}

# 进世界之后还有一段视觉取证：等玩家进来、砌方块、重放 10 秒、再截图。
# 这段是异步的，所以要单独等它的完成信号，不能拿"世界加载完"当终点。
$shotDeadline = (Get-Date).AddSeconds(120)
while ((Get-Date) -lt $shotDeadline) {
    if ((Test-Path $stdout) -and (Select-String -Path $stdout -Pattern "tab showcase screenshot taken" -Quiet)) {
        Start-Sleep -Seconds 2
        break
    }
    Start-Sleep -Seconds 2
}

if (-not (Test-Path $stdout)) {
    Write-Output "没有 launcher-stdout.log，启动失败"
    exit 1
}

$checks = @(
    @{ Name = "七个 jar 都被扫到";       Pattern = "scanned 7 jar\(s\), 7 mod\(s\), 0 problem" },
    @{ Name = "进到主菜单";              Pattern = "Sound engine started" },
    @{ Name = "自己开了测试世界";         Pattern = "title screen ready -> creating 'bridge-world'" },
    @{ Name = "世界真的加载完";           Pattern = "world loaded -> Bridge Test \(IntegratedServer\)" },
    @{ Name = "数据包进了世界仓库";       Pattern = "server packs = \[vanilla, mcbridge_mods_data\]" },
    @{ Name = "数据包被识别为已挂载";     Pattern = "server datapack mounted -> true" },
    @{ Name = "掉落表注册进服务端";       Pattern = "server loot table hello:blocks/init_block -> true" },
    @{ Name = "方块掉落自己的物品";       Pattern = "block drops -> 1 \[初始方块 x1\]" },
    @{ Name = "六件物品组件都绑好了";     Pattern = "stacks built after world load = 6" },
    @{ Name = "标签页内容生成出 6 格";    Pattern = "tab contents after world = 6 stack\(s\)" },
    @{ Name = "标签页里有方块物品";       Pattern = "tab has -> 初始方块" },
    @{ Name = "标签页里有 Forge 模组物品"; Pattern = "tab has -> 金物品" },
    @{ Name = "标签页里有 NeoForge 模组物品"; Pattern = "tab has -> 绿宝石物品" },
    @{ Name = "标签页里有标准写法模组物品"; Pattern = "tab has -> 星物品" },
    # 这一组是方块"真的能看见"的链路：状态 id 分配对了 → 客户端收到并解析成我们的方块 → 截图落盘。
    @{ Name = "方块状态 id 不是 0（不是 air）"; Pattern = "registered block -> hello:init_block BLOCK\? true ITEM\? true states=1 id=[1-9]\d*" },
    @{ Name = "服务端回读到自己的方块";       Pattern = "showcase readback .* -> Block\{hello:init_block\}" },
    @{ Name = "服务端数出放下的方块";          Pattern = "showcase our blocks around player = [1-9]" },
    @{ Name = "客户端回读到同一个方块";        Pattern = "client readback .* -> Block\{hello:init_block\}" },
    @{ Name = "客户端用状态 id 反查得到它";    Pattern = "stateById\(\d+\) -> Block\{hello:init_block\}" },
    @{ Name = "截图动作真的发生";              Pattern = "showcase taking screenshot" },
    # GUI 档：创造物品栏是真打开、真选页、真渲染，不是只打印数据。
    @{ Name = "标签贴图数组被扩到 9 项";        Pattern = "tab strip UNSELECTED_TOP_TABS -> 9 \(unsafe\)" },
    @{ Name = "创造页选中且内容 6 格";          Pattern = "tab showcase opened -> title 'Bridge Mods' items=6" },
    @{ Name = "创造页截图完成";                 Pattern = "tab showcase screenshot taken" },
    @{ Name = "客户端拿到 6 个带中文名的 Stack";  Pattern = "\[client\] tab stack -> hello:init_block '初始方块'" },
    # 真 Mixin：mixins.json + @Mixin/@Inject/@At，和上面那套 mcbridge:mixins 完全两条路
    @{ Name = "真 @Mixin 类被发现";            Pattern = '\[loader\] @Mixin HEAD net\.minecraft\.client\.Minecraft#run\(\)V -> example\.mixinmod\.mixin\.RunMixin#bridge\$onRunHead' },
    @{ Name = "真 Mixin 注入进字节码";          Pattern = '\[injected\] mixin:mixinmod:example\.mixinmod\.mixin\.RunMixin#bridge\$onRunHead@HEAD:run' },
    @{ Name = "真 Mixin 处理代码跑了";          Pattern = "\[mixinmod\] real @Mixin fired: Minecraft#run HEAD \(descriptor form\)" },
    @{ Name = "CallbackInfo 处理方法被接受";    Pattern = 'RunMixin#bridge\$onRunHeadWithInfo \(CallbackInfo' },
    @{ Name = "cancel() 被 HEAD 桥接受";      Pattern = "cancel\(\) accepted" },
    @{ Name = "cancelable() 返回 0";          Pattern = "\[mixinmod\] probe target cancelable = 0" },
    @{ Name = "cancel 后 value 仍是 101";      Pattern = "\[mixinmod\] probe target value after cancel = 101" },
    @{ Name = "CallbackInfoReturnable 跑了";   Pattern = "\[mixinmod\] returnable HEAD, setReturnValue\(777\)" },
    @{ Name = "returnable() 返回 777";        Pattern = "\[mixinmod\] probe target returnable = 777" },
    @{ Name = "returnable 后 value 仍是 101";   Pattern = "\[mixinmod\] probe target value after returnable = 101" },
    @{ Name = "引用返回值走 checkcast";        Pattern = "\[mixinmod\] probe target returnableString = bridge" },
    @{ Name = "boolean 返回值走 Z 路径";       Pattern = "\[mixinmod\] probe target returnableBool = false" },
    @{ Name = "三种返回后 value 仍是 101";     Pattern = "\[mixinmod\] probe target value after returnables = 101" },
    @{ Name = "@Redirect(FIELD) 识别 putfield"; Pattern = "@Redirect\(FIELD\).*ProbeTarget#set.*write" },
    @{ Name = "putfield 改写 1 处";            Pattern = "redirected 1 field write\(s\)" },
    @{ Name = "写路径处理方法收到 5";           Pattern = "\[mixinmod\] @Redirect\(FIELD\) write value = 5" },
    @{ Name = "写路径真的改了字段";             Pattern = "\[mixinmod\] probe target value after set = 15" },
    @{ Name = "@Inject(FIELD) 登记到字段";      Pattern = "on field .*ProbeTarget\.value:I" },
    @{ Name = "FIELD 注入 before write";        Pattern = "\[mixinmod\] @Inject\(FIELD\) before write, value = 101" },
    @{ Name = "FIELD 注入 before read";         Pattern = "\[mixinmod\] @Inject\(FIELD\) before read, value = 15" },
    @{ Name = "@At(RETURN) 单 return 覆盖";       Pattern = "onRunReturnPoint @At\(RETURN\) covers 1 return" },
    @{ Name = "TitleScreen TAIL 跑了";          Pattern = "\[mixinmod\] real @Mixin fired: TitleScreen#init TAIL" },
    @{ Name = "@Shadow 读到 7";                 Pattern = "\[mixinmod\] shadow read at HEAD = 7" },
    @{ Name = "@Shadow 写回后 101";             Pattern = "\[mixinmod\] probe target after bump = 101" },
    @{ Name = "RETURN 处读到 101";              Pattern = "\[mixinmod\] shadow read at RETURN = 101" },
    @{ Name = "@Redirect 改了调用指令";          Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#composed" },
    @{ Name = "@At(RETURN) 多 return 覆盖 3 条"; Pattern = "atPickReturn @At\(RETURN\) covers 3 return" },
    @{ Name = "@At(INVOKE) 登记了";             Pattern = "before example\.mixinmod\.mixin\.ProbeTarget\.read\(\)I" },
    @{ Name = "@Inject 在调用前跑了";           Pattern = "\[mixinmod\] @Inject before read\(\) call" },
    @{ Name = "@At(INVOKE) ordinal 登记";        Pattern = "beforeSecondRead @At\(INVOKE\) ordinal=1" },
    @{ Name = "ordinal 只命中第二次";            Pattern = "\[mixinmod\] @Inject before second read\(\) call" },
    @{ Name = "twice() 返回 202";                 Pattern = "\[mixinmod\] probe target twice = 202" },
    @{ Name = "@At(RETURN) ordinal 登记";        Pattern = "atPickThirdReturn @At\(RETURN\) ordinal=2" },
    @{ Name = "RETURN ordinal 命中第三条";       Pattern = "\[mixinmod\] pick third RETURN point" },
    @{ Name = "@ModifyArg 登记";                 Pattern = "@ModifyArg example\.mixinmod\.mixin\.ProbeTarget#adjusted\(\)I.*add\(II\)I index=0" },
    @{ Name = "@ModifyArg 改指令";               Pattern = "\[agent\] modified arg 0 of 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#adjusted" },
    @{ Name = "@ModifyArg 收到 3";               Pattern = "\[mixinmod\] @ModifyArg saw first arg 3" },
    @{ Name = "adjusted() 返回 17";              Pattern = "\[mixinmod\] probe target adjusted = 17" },
    @{ Name = "静态 @ModifyArg 登记";            Pattern = "@ModifyArg example\.mixinmod\.mixin\.ProbeTarget#staticAdjusted\(\)I.*mul\(II\)I index=0" },
    @{ Name = "静态 @ModifyArg 改指令";          Pattern = "\[agent\] modified arg 0 of 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#staticAdjusted .* \(static\)" },
    @{ Name = "静态 @ModifyArg 收到 3";          Pattern = "\[mixinmod\] @ModifyArg static saw first arg 3" },
    @{ Name = "staticAdjusted() 返回 120";       Pattern = "\[mixinmod\] probe target staticAdjusted = 120" },
    @{ Name = "@Redirect(FIELD) 登记";           Pattern = "@Redirect\(FIELD\) example\.mixinmod\.mixin\.ProbeTarget#rawValue\(\)I.*ProbeTarget\.value:I.*redirectValueField" },
    @{ Name = "@Redirect(FIELD) 改指令";         Pattern = "\[agent\] redirected 1 field read\(s\) in example/mixinmod/mixin/ProbeTarget#rawValue" },
    @{ Name = "@Redirect(FIELD) 被调用";         Pattern = "\[mixinmod\] @Redirect\(FIELD\) read value" },
    @{ Name = "rawValue() 返回 555";             Pattern = "\[mixinmod\] probe target rawValue = 555" },
    @{ Name = "@Shadow 方法改写 2 个";           Pattern = "ShadowMixin rewrote 4 @Shadow method\(s\)" },
    @{ Name = "影子方法 plain() = 7";            Pattern = "\[mixinmod\] shadow method plain = 7" },
    @{ Name = "影子方法 plainAdd(4) = 5";        Pattern = "\[mixinmod\] shadow method plainAdd\(4\) = 5" },
    @{ Name = "static 影子 plainStatic = 11";     Pattern = "\[mixinmod\] shadow static plainStatic = 11" },
    @{ Name = "static 影子 plainStaticAdd(4) = 6"; Pattern = "\[mixinmod\] shadow static plainStaticAdd\(4\) = 6" },
    @{ Name = "pick(1) = 1";                    Pattern = "probe target pick\(1\) = 1" },
    @{ Name = "@Redirect 带参改指令";            Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#sum" },
    @{ Name = "@Redirect 收到 3,4";              Pattern = "\[mixinmod\] @Redirect intercepted add\(3,4\)" },
    @{ Name = "sum() 返回 99";                   Pattern = "\[mixinmod\] probe target sum = 99" },
    @{ Name = "静态 @Redirect 改指令";           Pattern = "\[agent\] redirected 1 call\(s\) in example/mixinmod/mixin/ProbeTarget#staticSum .* \(static\)" },
    @{ Name = "静态 @Redirect 被调用";           Pattern = "\[mixinmod\] @Redirect intercepted static mul\(3,4\)" },
    @{ Name = "staticSum() 返回 77";             Pattern = "\[mixinmod\] probe target staticSum = 77" },
    @{ Name = "composed() 返回 42";              Pattern = "\[mixinmod\] probe target composed = 42" },
    # jar-in-jar
    @{ Name = "嵌套 jar 被解出来";              Pattern = 'nestedmod-1\.0\.0\.jar nested jars = 1' },
    @{ Name = "入口真的用到嵌套库";              Pattern = '\[nestedmod\] entrypoint, lib says: hello from nested jar' },
    # Forge 侧 jar-in-jar
    @{ Name = "Forge 内层 jar 被解出来";         Pattern = 'forgenested-1\.0\.0\.jar nested jars = 1' },
    @{ Name = "Forge 入口用到内层库";             Pattern = '\[forgenested\] entrypoint, lib says: hello from nested jar' }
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

# 截图文件本身也是证据：本轮生成、不是空文件，而且应该是两张 ——
# 一张世界视角（方块真渲染出来了），一张创造物品栏（图标和标签页真渲染出来了）。
$newShots = @(Get-ChildItem $shots -Filter *.png -ErrorAction SilentlyContinue |
    Where-Object { $_.LastWriteTime -ge $runStart -and $_.Length -gt 0 })
if ($newShots.Count -ge 2) {
    Write-Output "  [通过] 截图落盘 $($newShots.Count) 张"
    foreach ($s in $newShots) { Write-Output "         $($s.Name) ($($s.Length) 字节)" }
} else {
    Write-Output "  [失败] 截图落盘：本轮只生成 $($newShots.Count) 张（期望 2 张）"
    $fail++
}

Stop-Minecraft
Write-Output ""
Write-Output "结果: $($checks.Count - $fail) 项通过, $fail 项失败"
exit $fail




