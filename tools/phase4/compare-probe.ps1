param(
    [string]$FabricLog = 'E:\Minecraft\.minecraft\versions\26.3-Fabric\fabric-probe.log',
    [string]$NeoLog = 'E:\Minecraft\.minecraft\versions\26.3-NeoForge_26.3.0.119\neo-probe2.log',
    [string]$MetaLog = 'E:\Minecraft\.minecraft\versions\26.3\meta-phase4probe.log',
    [string]$Out = 'C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\docs\evidence\meta-phase4-probe-comparison.json'
)
$ErrorActionPreference = 'Stop'

function Read-Text($path) {
    if (-not (Test-Path -LiteralPath $path)) { return '' }
    Get-Content -LiteralPath $path -Raw
}

function Probe-Snapshot($text, $loader) {
    $ticks = [regex]::Matches($text, 'PHASE4_PROBE tick=(\d+) items=(\d+) blocks=(\d+) entityTypes=(\d+)') |
        ForEach-Object {
            [ordered]@{
                tick = [int]$_.Groups[1].Value
                items = [int]$_.Groups[2].Value
                blocks = [int]$_.Groups[3].Value
                entityTypes = [int]$_.Groups[4].Value
            }
        }
    $byTick = [ordered]@{}
    foreach ($t in $ticks) { $byTick["tick$($t.tick)"] = $t }
    return [ordered]@{
        loader = $loader
        reachedTitle = [bool]($text -match 'Setting user: SuperPlayer')
        probeLines = @($ticks).Count
        tick20 = $byTick['tick20']
        tick100 = $byTick['tick100']
    }
}

$fabric = Probe-Snapshot (Read-Text $FabricLog) 'official-fabric'
$neo = Probe-Snapshot (Read-Text $NeoLog) 'official-neoforge'
$meta = Probe-Snapshot (Read-Text $MetaLog) 'modweft-meta'

function Same-Snapshot($a, $b) {
    return ($null -ne $a -and $null -ne $b -and
        $a.items -eq $b.items -and $a.blocks -eq $b.blocks -and $a.entityTypes -eq $b.entityTypes)
}

$checks = [ordered]@{
    fabricReachedTitle = $fabric.reachedTitle
    neoReachedTitle = $neo.reachedTitle
    metaReachedTitle = $meta.reachedTitle
    fabricTickProbe = ($null -ne $fabric.tick20 -and $null -ne $fabric.tick100)
    neoTickProbe = ($null -ne $neo.tick20 -and $null -ne $neo.tick100)
    metaTickProbe = ($null -ne $meta.tick20 -and $null -ne $meta.tick100)
    fabricNeoRegistryMatch = Same-Snapshot $fabric.tick20 $neo.tick20
    fabricMetaRegistryMatch = Same-Snapshot $fabric.tick20 $meta.tick20
    allThreeRegistryMatch = (Same-Snapshot $fabric.tick20 $neo.tick20) -and (Same-Snapshot $fabric.tick20 $meta.tick20)
    metaMixinApplied = [bool]((Read-Text $MetaLog) -match '\[mixin\] apply phase4probe\.mixins\.json:MinecraftTickProbe')
}
$checks.pass = $checks.fabricReachedTitle -and $checks.neoReachedTitle -and $checks.metaReachedTitle -and
    $checks.fabricTickProbe -and $checks.neoTickProbe -and $checks.metaTickProbe -and
    $checks.allThreeRegistryMatch -and $checks.metaMixinApplied

$report = [ordered]@{
    generatedAt = (Get-Date).ToString('o')
    probeMod = 'phase4probe-1.0.0.jar'
    description = 'One shared @Mixin tick probe, loaded by official Fabric, official NeoForge and ModWeft meta.'
    runtimes = [ordered]@{
        officialFabric = $fabric
        officialNeoforge = $neo
        meta = $meta
    }
    checks = $checks
}
$dir = Split-Path -Parent $Out
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $Out -Encoding UTF8
"PROBE_COMPARISON $Out"
"pass=$($checks.pass)"
"fabric tick20=$($fabric.tick20.items)/$($fabric.tick20.blocks)/$($fabric.tick20.entityTypes)"
"neo    tick20=$($neo.tick20.items)/$($neo.tick20.blocks)/$($neo.tick20.entityTypes)"
"meta   tick20=$($meta.tick20.items)/$($meta.tick20.blocks)/$($meta.tick20.entityTypes)"
if (-not $checks.pass) { exit 1 }
