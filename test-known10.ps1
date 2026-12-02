# 10 Mod 隔离兼容性矩阵：每个目录单独启动一次 26.3，跑主菜单 + 进世界，收集日志。
param(
    [string[]]$Only = @(),
    [int]$WaitSeconds = 150
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'config.ps1')
$root = Join-Path $McDir 'mods-known10'
$results = Join-Path $ResultsDir 'known10'
$stdout = Join-Path $McDir 'logs\launcher-stdout.log'
$all = @('lithium','ferritecore','entityculling','immediatelyfast','appleskin','modmenu','mousetweaks','jade','veinminer','continuity')
if ($Only.Count -gt 0) { $all = $all | Where-Object { ($Only -split ',') -contains $_ } }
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
    $t0 = Get-Date
    Push-Location (Join-Path $RepoRoot 'launcher')
    try {
        & $Python crossloader.py launch $McVersion --game-dir $McDir --username CrossLoader --java java `
            $arg --jvm-arg=-Dmcbridge.openworld=1 --jvm-arg=-Dmcbridge.screenshot=1 --jvm-arg=-Dmcbridge.gameDir=$McDir *> (Join-Path $results "$name-launcher.txt")
    } finally { Pop-Location }
    Start-Sleep -Seconds $WaitSeconds
    Stop-Game
    Start-Sleep -Seconds 1
    $log = Join-Path $results "$name.log"
    if (Test-Path $stdout) { Copy-Item $stdout $log -Force } else { Set-Content $log "(no launcher-stdout.log)" }

    $text = Get-Content $log -Raw
    $loaded = [bool]($text -match "\[loader\] (loaded|registered mixin-only) $([regex]::Escape($name)) ")
    $entryFailed = [bool]($text -match "entrypoint failed: $([regex]::Escape($name))")
    $world = [bool]($text -match "world loaded -> Bridge Test")
    $shot = [bool]($text -match "showcase taking screenshot")
    $crash = [bool]($text -match "Game crashed|ExceptionInInitializerError|Minecraft Crash Report|java\.lang\.(NoClassDefFoundError|VerifyError|ClassFormatError)")
    $unsupported = ([regex]::Matches($text, "mixin unsupported|skipped:.*only supports|@Mixin .* skipped|failed:|threw:")).Count
    $problems = ([regex]::Matches($text, "\[loader\] .* (failed|threw|problem)")).Count
    $status = if ($loaded -and $world -and -not $entryFailed -and -not $crash) { "PASS" } else { "FAIL" }
    $reason = @()
    if (-not $loaded) { $reason += "not-loaded" }
    if ($entryFailed) { $reason += "entrypoint-failed" }
    if (-not $world) { $reason += "no-world" }
    if ($crash) { $reason += "crash" }
    if ($unsupported -gt 0) { $reason += "partial($unsupported)" }
    $summary += [pscustomobject]@{ Mod=$name; Status=$status; Loaded=$loaded; World=$world; Shot=$shot; Crash=$crash; Issues=$problems; Reason=($reason -join ',') }
    $summary[-1] | Format-List | Out-String | Write-Output
    Write-Output ("elapsed {0:n1}s log {1:n0} bytes" -f ((Get-Date)-$t0).TotalSeconds, (Get-Item $log).Length)
}

Write-Output "===== SUMMARY ====="
$summary | Format-Table Mod,Status,Loaded,World,Shot,Crash,Issues,Reason -AutoSize | Out-String | Write-Output
$summary | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $results "summary.json") -Encoding UTF8

