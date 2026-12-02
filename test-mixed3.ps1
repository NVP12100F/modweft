# 三种加载器混合启动：Fabric + Forge + NeoForge 的 jar 同目录，platform=auto。
param(
    [int]$WaitSeconds = 180
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'config.ps1')
$root = Join-Path $McDir 'mods-mixed3'
$results = Join-Path $ResultsDir 'mixed3'
$stdout = Join-Path $McDir 'logs\launcher-stdout.log'
New-Item -ItemType Directory -Force -Path $results | Out-Null

$expected = @(
    @{ Id = 'lithium';        Loader = 'fabric';   Entry = 'fabric-mod' },
    @{ Id = 'ferritecore';    Loader = 'fabric';   Entry = 'mixin-only' },
    @{ Id = 'continuity';     Loader = 'fabric';   Entry = 'fabric-mod' },
    @{ Id = 'iceberg';        Loader = 'forge';    Entry = 'mod' },
    @{ Id = 'terrablender';   Loader = 'forge';    Entry = 'mod' },
    @{ Id = 'cherishedworlds';Loader = 'forge';    Entry = 'mod' },
    @{ Id = 'clumps';         Loader = 'neoforge'; Entry = 'mod' },
    @{ Id = 'controlling';    Loader = 'neoforge'; Entry = 'mod' },
    @{ Id = 'cloth_config';   Loader = 'neoforge'; Entry = 'mod' }
)

function Stop-Game {
    Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object { $_.CommandLine -like "*$McVersion.jar*" } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
}

Stop-Game
Start-Sleep -Seconds 2
# 每次混加测试从干净存档开始，避免 createFreshLevel 撞到已存在的 bridge-world。
Remove-Item -Recurse -Force (Join-Path $McDir 'saves\bridge-world') -ErrorAction SilentlyContinue
Remove-Item $stdout -Force -ErrorAction SilentlyContinue

$arg = "--jvm-arg=-javaagent:$AgentJar=$root"
$t0 = Get-Date
Push-Location (Join-Path $RepoRoot 'launcher')
try {
    & $Python crossloader.py launch $McVersion --game-dir $McDir --username CrossLoader --java java `
        $arg --jvm-arg=-Dmcbridge.openworld=1 --jvm-arg=-Dmcbridge.screenshot=1 --jvm-arg=-Dmcbridge.gameDir=$McDir `
        --jvm-arg=-Dmcbridge.platform=auto *> (Join-Path $results "mixed-launcher.txt")
} finally { Pop-Location }
Start-Sleep -Seconds $WaitSeconds
Stop-Game
Start-Sleep -Seconds 1

$log = Join-Path $results "mixed.log"
if (Test-Path $stdout) { Copy-Item $stdout $log -Force } else { Set-Content $log "(no launcher-stdout.log)" }
$text = Get-Content $log -Raw

$rows = @()
foreach ($m in $expected) {
    $id = [regex]::Escape($m.Id)
    $loaded  = [bool]($text -match "\[loader\] (loaded|registered mixin-only) $id ")
    $modCtor = [bool]($text -match "\[loader\] $id @Mod constructor finished")
    $mixin   = [bool]($text -match "\[loader\] registered mixin-only $id ")
    $ctorFail= [bool]($text -match "\[loader\] $id @Mod constructor failed")
    $entryThrew = [bool]($text -match "\[loader\] $id entrypoint threw")
    $entry   = if ($m.Entry -eq 'mixin-only') { $mixin } elseif ($m.Entry -eq 'fabric-mod') { $loaded -and -not $entryThrew } else { ($modCtor -or $mixin) }
    $rows += [pscustomobject]@{
        Loader=$m.Loader; Mod=$m.Id; Loaded=$loaded; Entry=$entry;
        Ctor=$modCtor; MixinOnly=$mixin; CtorFailed=$ctorFail; EntryThrew=$entryThrew
    }
}

$world = [bool]($text -match "world loaded -> Bridge Test")
$shot = [bool]($text -match "showcase taking screenshot")
$crash = [bool]($text -match "Minecraft Crash Report|Game crashed|OutOfMemoryError|java\.lang\.(VerifyError|ClassFormatError)")
$duplicate = ([regex]::Matches($text, "Duplicate mod id|duplicate mod|already loaded with id")).Count
$classloaderErr = ([regex]::Matches($text, "ClassNotFoundException|NoClassDefFoundError|LinkageError|IncompatibleClassChangeError")).Count
$globalPass = ($rows | Where-Object { -not ($_.Loaded -and $_.Entry -and -not $_.CtorFailed -and -not $_.EntryThrew) }).Count -eq 0 -and $world -and -not $crash -and $duplicate -eq 0

$report = [pscustomobject]@{
    Mods=$rows
    World=$world
    Screenshot=$shot
    Crash=$crash
    Duplicates=$duplicate
    ClassLoaderErrors=$classloaderErr
    Status=if($globalPass){'PASS'}else{'FAIL'}
    Elapsed=((Get-Date)-$t0).TotalSeconds
    Log=$log
}
$report | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $results "summary.json") -Encoding UTF8

$rows | Format-Table Loader,Mod,Loaded,Ctor,MixinOnly,Entry,CtorFailed,EntryThrew -AutoSize | Out-String -Width 180 | Write-Output
$report | Select-Object Status,World,Screenshot,Crash,Duplicates,ClassLoaderErrors,Elapsed | Format-List | Out-String | Write-Output
Write-Output ("log {0:n0} bytes" -f (Get-Item $log).Length)
if (-not $globalPass) { exit 1 }
