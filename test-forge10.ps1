# Forge / NeoForge 10 Mod 隔离兼容性矩阵。
# 每个目录单独启动一次 26.3，跑主菜单 + 进世界，收集日志。
param(
    [string]$Loader = "forge",          # forge | neoforge
    [string[]]$Only = @(),
    [int]$WaitSeconds = 150
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'config.ps1')
$root = Join-Path $McDir "mods-$($Loader)10"
$results = Join-Path $ResultsDir "$($Loader)10"
$stdout = Join-Path $McDir 'logs\launcher-stdout.log'
# 默认只跑固定的 10 个目标 Mod。mods-forge10 里还有依赖和后来补下的候选，
# 直接按目录全扫会把 BetterAdvancements 这类新增项混进来，矩阵就不再是
# 同一组基线。要扩展覆盖时显式传 -Only。
$targets = if ($Loader -eq "neoforge") {
    @('appleskin','cloth_config','clumps','controlling','entityculling',
      'ferritecore','immediatelyfast','lithium','mousetweaks','nochatreports')
} else {
    @('cherishedworlds','fastipping','forgeconfigapiport','geckolib','iceberg',
      'mousetweaks','nochatreports','spark','terrablender','xaerominimap')
}
if ($Only.Count -gt 0) {
    # 显式 -Only 允许测默认 10 之外的新候选（例如 betteradvancements）。
    $all = $Only -split ',' | Where-Object { Test-Path (Join-Path $root $_) }
} else {
    $all = $targets
}
New-Item -ItemType Directory -Force -Path $results | Out-Null

function Stop-Game {
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object { $_.CommandLine -like "*$McVersion.jar*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

$summary = @()
foreach ($name in $all) {
    Write-Output "===== $name ====="
    Stop-Game
    Start-Sleep -Seconds 2
    Remove-Item $stdout -Force -ErrorAction SilentlyContinue
    $modDir = Join-Path $root $name
    if (-not (Test-Path $modDir)) { Write-Output "MISSING $modDir"; continue }
    $arg = "--jvm-arg=-javaagent:$AgentJar=$modDir"
    $platformArg = "--jvm-arg=-Dmcbridge.platform=$Loader"
    $t0 = Get-Date
    Push-Location (Join-Path $RepoRoot 'launcher')
    try {
        & $Python crossloader.py launch $McVersion --game-dir $McDir --username CrossLoader --java java `
            $arg --jvm-arg=-Dmcbridge.openworld=1 --jvm-arg=-Dmcbridge.screenshot=1 $platformArg --jvm-arg=-Dmcbridge.gameDir=$McDir *> (Join-Path $results "$name-launcher.txt")
    } finally { Pop-Location }
    Start-Sleep -Seconds $WaitSeconds
    Stop-Game
    Start-Sleep -Seconds 1
    $log = Join-Path $results "$name.log"
    if (Test-Path $stdout) { Copy-Item $stdout $log -Force } else { Set-Content $log "(no launcher-stdout.log)" }

    $text = Get-Content $log -Raw
    $loaded = [bool]($text -match "\[loader\] (loaded|registered mixin-only) $([regex]::Escape($name)) ")
    $entryFailed = [bool]($text -match "entrypoint failed: $([regex]::Escape($name))")
    # Forge/NeoForge 真实 Mod 的入口是 @Mod 构造器，不能只看 "loaded"。
    $constructorOk = [bool]($text -match "\[loader\] $([regex]::Escape($name)) @Mod constructor finished")
    $constructorFailed = [bool]($text -match "\[loader\] $([regex]::Escape($name)) @Mod constructor failed")
    $mixinOnly = [bool]($text -match "\[loader\] registered mixin-only $([regex]::Escape($name)) ")
    $world = [bool]($text -match "world loaded -> Bridge Test")
    $shot = [bool]($text -match "showcase taking screenshot")
    $crash = [bool]($text -match "Minecraft Crash Report|Game crashed|OutOfMemoryError|java\.lang\.(VerifyError|ClassFormatError)")
    $unsupported = ([regex]::Matches($text, "mixin unsupported|skipped:.*only supports|@Mixin .* skipped|failed:|threw:")).Count
    $problems = ([regex]::Matches($text, "\[loader\] .* (failed|threw|problem)")).Count
    $ctorHealthy = $constructorOk -or $mixinOnly
    # 探针模组（capneo / fmlprobe）没有 @Mod 构造器，结果由它们自己打印的
    # "[<id>] result = PASS" 判定，别按真实 Mod 的口径记成 no-ctor。
    $probePass = [bool]($text -match "\[$([regex]::Escape($name))\] result = PASS")
    if ($probePass) { $ctorHealthy = $true }
    $status = if ($loaded -and $ctorHealthy -and $world -and -not $constructorFailed -and -not $entryFailed -and -not $crash) { "PASS" } else { "FAIL" }
    $reason = @()
    if (-not $loaded) { $reason += "not-loaded" }
    if (-not $ctorHealthy) { $reason += "no-ctor" }
    if ($constructorFailed) { $reason += "ctor-failed" }
    if ($entryFailed) { $reason += "entrypoint-failed" }
    if (-not $world) { $reason += "no-world" }
    if ($crash) { $reason += "crash" }
    if ($unsupported -gt 0) { $reason += "partial($unsupported)" }
    $summary += [pscustomobject]@{ Mod=$name; Status=$status; Loaded=$loaded; Ctor=$constructorOk;
        World=$world; Shot=$shot; Crash=$crash; Issues=$problems; Reason=($reason -join ',') }
    $summary[-1] | Format-List | Out-String | Write-Output
    Write-Output ("elapsed {0:n1}s log {1:n0} bytes" -f ((Get-Date)-$t0).TotalSeconds, (Get-Item $log).Length)
}

Write-Output "===== SUMMARY $($Loader.ToUpper()) ====="
$summary | Format-Table Mod,Status,Loaded,Ctor,World,Shot,Crash,Issues,Reason -AutoSize | Out-String | Write-Output
$summary | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $results "summary.json") -Encoding UTF8

