# Twilight Forest: Re26（Fabric 26.3）单 Mod 启动测试。
param(
    [int]$WaitSeconds = 480,
    [string]$Platform = 'fabric',
    [switch]$Reload
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'config.ps1')
$root = Join-Path $McDir 'mods-twilight'
# TF/普通世界测试用的是 bridge-normal-world（见 WorldEntryMixin），不是 mixed3 的 bridge-world。
$world = Join-Path $McDir 'saves\bridge-normal-world'
$results = Join-Path $ResultsDir 'twilight'
$stdout = Join-Path $McDir 'logs\launcher-stdout.log'
New-Item -ItemType Directory -Force -Path $results | Out-Null

function Stop-Game {
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object { $_.CommandLine -like "*$McVersion.jar*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

Stop-Game
Start-Sleep -Seconds 2
if (-not $Reload -and (Test-Path -LiteralPath $world)) {
    Remove-Item -LiteralPath $world -Recurse -Force
    Write-Output "removed old bridge-normal-world for fresh run"
}
Remove-Item $stdout -Force -ErrorAction SilentlyContinue

$arg = "--jvm-arg=-javaagent:$AgentJar=$root"
$reloadArg = if ($Reload) { '--jvm-arg=-Dmcbridge.reloadworld=1' } else { $null }
$t0 = Get-Date
Push-Location (Join-Path $RepoRoot 'launcher')
try {
    & $Python crossloader.py launch $McVersion --game-dir $McDir --username CrossLoader --java (Join-Path $JdkBin 'java.exe') `
        --memory 900M --jvm-arg=-Xms256M --jvm-arg=-XX:-AlwaysPreTouch --jvm-arg=-XX:MaxMetaspaceSize=512M --jvm-arg=-XX:HeapBaseMinAddress=8G `
        $arg --jvm-arg=-Dmcbridge.openworld=1 --jvm-arg=-Dmcbridge.screenshot=1 --jvm-arg=-Dmcbridge.normalworld=1 --jvm-arg=-Dmcbridge.lowrender=1 --jvm-arg=-Dmcbridge.tfworld=1 --jvm-arg=-Dmcbridge.tfwalk=1 $reloadArg `
        --jvm-arg=-Dmcbridge.platform=$Platform --jvm-arg=-Dmcbridge.gameDir=$McDir *> (Join-Path $results "twilight-launcher.txt")
} finally { Pop-Location }
$deadline = (Get-Date).AddSeconds($WaitSeconds)
$shotSeen = $false
while ((Get-Date) -lt $deadline) {
    if (Test-Path $stdout) {
        $snap = Get-Content $stdout -Raw -ErrorAction SilentlyContinue
        if ($snap -match 'showcase taking screenshot') {
            $shotSeen = $true
            break
        }
    }
    Start-Sleep -Seconds 5
}
if ($shotSeen) { Start-Sleep -Seconds 20 }
Stop-Game
Start-Sleep -Seconds 1

$log = Join-Path $results "twilight.log"
if (Test-Path $stdout) { Copy-Item $stdout $log -Force } else { Set-Content $log "(no launcher-stdout.log)" }
$text = Get-Content $log -Raw

$loaded = [bool]($text -match "\[loader\] (loaded|registered mixin-only) twilightforest ")
$entryThrew = [bool]($text -match "\[loader\] twilightforest entrypoint (threw|failed)")
$world = [bool]($text -match "world loaded -> Bridge Test")
$shot = [bool]($text -match "showcase taking screenshot")
$crash = [bool]($text -match "Minecraft Crash Report|Game crashed|OutOfMemoryError|java\.lang\.(VerifyError|ClassFormatError)")
$duplicate = ([regex]::Matches($text, "Duplicate mod id|duplicate mod|already loaded with id")).Count
$classErrors = ([regex]::Matches($text, "ClassNotFoundException|NoClassDefFoundError|LinkageError|IncompatibleClassChangeError")).Count
$status = if ($loaded -and -not $entryThrew -and $world -and $shot -and -not $crash -and $duplicate -eq 0) { "PASS" } else { "FAIL" }

$report = [pscustomobject]@{
    Mod='twilightforest'
    Version='4.8.4216'
    Platform=$Platform
    Status=$status
    Loaded=$loaded
    EntryThrew=$entryThrew
    World=$world
    Screenshot=$shot
    Crash=$crash
    Duplicates=$duplicate
    ClassLoaderErrors=$classErrors
    Elapsed=((Get-Date)-$t0).TotalSeconds
    Log=$log
}
$report | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $results "summary.json") -Encoding UTF8

$report | Format-List | Out-String | Write-Output
Write-Output ("log {0:n0} bytes" -f (Get-Item $log).Length)
if ($status -ne 'PASS') { exit 1 }

