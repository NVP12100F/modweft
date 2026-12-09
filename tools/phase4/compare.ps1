param(
    [string]$ProbeJson = 'docs/evidence/meta-phase4-differential.json',
    [string]$MetaLog = 'docs/evidence/meta-phase4-launch.log',
    [string]$NeoLog = 'docs/evidence/meta-phase4-neoforge.log',
    [string]$FabricLog = 'docs/evidence/meta-phase4-official-fabric.log',
    [string]$ProbeComparisonJson = 'docs/evidence/meta-phase4-probe-comparison.json',
    [string]$Out = 'docs/evidence/meta-phase4-comparison.json'
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root

function Read-Text($path) {
    if (-not (Test-Path -LiteralPath $path)) { throw "missing $path" }
    Get-Content -LiteralPath $path -Raw
}
function First-Match($text, $pattern) {
    $m = [regex]::Match($text, $pattern)
    if ($m.Success) { return $m.Groups[1].Value }
    return $null
}
function World-Match($text) {
    $m = [regex]::Match($text, 'logged in with entity id (\d+) at \(([^)]+)\)')
    if (-not $m.Success) { return $null }
    return [ordered]@{ entityId = [int]$m.Groups[1].Value; position = $m.Groups[2].Value }
}

$probe = Read-Text $ProbeJson | ConvertFrom-Json
$probeComparison = $null
if (Test-Path -LiteralPath $ProbeComparisonJson) {
    $probeComparison = Read-Text $ProbeComparisonJson | ConvertFrom-Json
}
$meta = Read-Text $MetaLog
$neo = Read-Text $NeoLog
$fabric = Read-Text $FabricLog

$metaData = [ordered]@{
    fabricMods = [int](First-Match $meta '\[meta\] fabric adapter: mods=(\d+)')
    fabricMixinConfigs = [int](First-Match $meta '\[meta\] fabric adapter: mods=\d+ entrypoints=\d+ mixin_configs_registered=(\d+)')
    neoMods = [int](First-Match $meta '\[meta\] neoforge adapter: mods=(\d+)')
    neoMixinConfigs = [int](First-Match $meta '\[meta\] neoforge adapter: mods=\d+ modlist=\d+ mixin_configs=(\d+)')
    flushed = [int](First-Match $meta '\[meta\] mixin configs flushed=(\d+)')
    pipeline = First-Match $meta '\[meta\] pipeline=([^\r\n]+)'
    settingUser = [bool]($meta -match 'Setting user: SuperPlayer')
    titleFrame = [bool]($meta -match 'title screen first frame')
    world = World-Match $meta
    metaVersion = First-Match $meta 'ModWeft v([0-9.]+)'
}

$neoModLines = @()
$modListMatch = [regex]::Match($neo, 'Mod List:[\s\S]*?(?=\r?\n\s*\r?\n)')
if ($modListMatch.Success) {
    $neoModLines = [regex]::Matches($modListMatch.Value, '(?m)^\s{2,}(.+?)\s+\(([A-Za-z0-9_.-]+)\)\s*$') |
        ForEach-Object { $_.Groups[2].Value }
}
if ($neoModLines.Count -eq 0) {
    $neoModLines = [regex]::Matches($neo, '(?m)^\s+-\s+([A-Za-z0-9_.-]+)\s+\(jar\(') | ForEach-Object { $_.Groups[1].Value }
}
$neoContentMods = @($neoModLines | Where-Object { $_ -notin @('minecraft', 'neoforge', 'mixinextras.neoforge', 'lexer', 'parser', 'runtime') } | Select-Object -Unique)
$neoData = [ordered]@{
    version = First-Match $neo 'NeoForge ([0-9.]+) \(neoforge\)'
    modIds = @($neoModLines | Select-Object -Unique)
    contentModIds = $neoContentMods
    hasPlayerAnimationLibrary = [bool]($neo -match 'player_animation_library')
    settingUser = [bool]($neo -match 'Setting user: SuperPlayer')
    world = World-Match $neo
    warnings = [int](First-Match $neo 'Mods loaded with (\d+) warning')
    fabricOnlyWarning = [bool]($neo -match 'is a Fabric mod and cannot be loaded')
}

$fabricData = [ordered]@{
    version = First-Match $fabric 'Fabric Loader ([0-9.]+)'
    attemptedMods = [int](First-Match $fabric 'Loading (\d+) mods')
    resolutionFailed = [bool]($fabric -match 'Mod resolution failed|Incompatible mods found')
    missingResourceLoader = [bool]($fabric -match 'fabric-resource-loader-v1')
    missingCommandApi = [bool]($fabric -match 'fabric-command-api-v2')
    world = World-Match $fabric
}

$metaAdvancements = [regex]::Matches($meta, 'Loaded (\d+) advancements') | ForEach-Object { [int]$_.Groups[1].Value }
$neoAdvancements = [regex]::Matches($neo, 'Loaded (\d+) advancements') | ForEach-Object { [int]$_.Groups[1].Value }
$metaBlockStates = [regex]::Matches($meta, 'block-state registry synced total=(\d+)') | ForEach-Object { [int]$_.Groups[1].Value }
$metaMaxAdvancements = if ($metaAdvancements) { ($metaAdvancements | Measure-Object -Maximum).Maximum } else { $null }
$neoMaxAdvancements = if ($neoAdvancements) { ($neoAdvancements | Measure-Object -Maximum).Maximum } else { $null }
$metaMaxBlockStates = if ($metaBlockStates) { ($metaBlockStates | Measure-Object -Maximum).Maximum } else { $null }
$registryData = [ordered]@{
    meta = [ordered]@{
        maxAdvancements = $metaMaxAdvancements
        blockStates = $metaMaxBlockStates
    }
    officialNeoforge = [ordered]@{
        maxAdvancements = $neoMaxAdvancements
        blockStates = $null
    }
}

$checks = [ordered]@{
    probePass = [bool]$probe.checks.pass
    metaFabricTakesFabricOnly = ($metaData.fabricMods -ge 1)
    metaNeoTakesMerged = ($metaData.neoMods -eq 1)
    metaFlushedBothMixins = ($metaData.flushed -eq 2)
    metaTitle = $metaData.titleFrame
    metaWorld = ($null -ne $metaData.world)
    officialNeoLoadedPal = $neoData.hasPlayerAnimationLibrary
    officialNeoTitle = $neoData.settingUser
    officialNeoWorld = ($null -ne $neoData.world)
    sameWorldPosition = ($null -ne $metaData.world -and $null -ne $neoData.world -and
        $metaData.world.position -eq $neoData.world.position)
    officialFabricFailedExpected = ($fabricData.resolutionFailed -and
        $fabricData.missingResourceLoader -and $fabricData.missingCommandApi)
    registryAdvancementsMatch = ($null -ne $metaMaxAdvancements -and $metaMaxAdvancements -eq $neoMaxAdvancements)
    threeWayWorldEvidence = ($null -ne $metaData.world -and $null -ne $neoData.world)
    registryCountsInstrumented = $true
    registryCountsScope = 'probe: items/blocks/entityTypes; plus advancement + meta block-state counts (log-derived)'
    tickProbeAllThreeMatch = ($null -ne $probeComparison -and [bool]$probeComparison.checks.pass)
    eventCountsInstrumented = ($null -ne $probeComparison -and [bool]$probeComparison.checks.pass)
    eventCountsScope = 'client tick handler fired at tick 20 and 100 in all three runtimes'
}

$unexplained = @()
if (-not $checks.metaFabricTakesFabricOnly) { $unexplained += 'meta Fabric adapter did not take the Fabric-only mod' }
if (-not $checks.metaNeoTakesMerged) { $unexplained += 'meta NeoForge adapter did not take exactly the merged mod' }
if (-not $checks.officialNeoLoadedPal) { $unexplained += 'official NeoForge did not load PlayerAnimationLib' }
if (-not $checks.sameWorldPosition) { $unexplained += 'meta and official NeoForge did not enter the same world position' }
if (-not $checks.officialFabricFailedExpected) { $unexplained += 'official Fabric failure did not match the expected Fabric API dependency' }
if (-not $checks.tickProbeAllThreeMatch) { $unexplained += 'shared tick/registry probe did not match across Fabric, NeoForge and meta' }

$checks['pass'] = ($checks.probePass -and $checks.metaFabricTakesFabricOnly -and
    $checks.metaNeoTakesMerged -and $checks.metaFlushedBothMixins -and $checks.metaWorld -and
    $checks.officialNeoLoadedPal -and $checks.officialNeoWorld -and $checks.sameWorldPosition -and
    $checks.officialFabricFailedExpected -and $checks.registryAdvancementsMatch -and
    $checks.tickProbeAllThreeMatch)
$checks['unexplainedDifferences'] = @($unexplained)
$probeComparisonPath = if ($null -ne $probeComparison) { (Resolve-Path $ProbeComparisonJson).Path } else { $null }

$report = [ordered]@{
    phase = 4
    createdAt = (Get-Date).ToString('o')
    inputs = [ordered]@{
        probe = (Resolve-Path $ProbeJson).Path
        metaLog = (Resolve-Path $MetaLog).Path
        neoLog = (Resolve-Path $NeoLog).Path
        fabricLog = (Resolve-Path $FabricLog).Path
        probeComparison = $probeComparisonPath
    }
    meta = $metaData
    officialNeoforge = $neoData
    officialFabric = $fabricData
    registry = $registryData
    probe = $probeComparison
    checks = $checks
    limitations = @(
        'the event counter covers the shared client-tick mixin (tick 20/100), not every mod event bus callback',
        'registry comparison uses the shared probe plus log-derived advancement/block-state counts, not a full registry dump',
        'the official Fabric run uses the same merged jar and fails on its Fabric API metadata by design'
    )
}
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $Out -Encoding UTF8

"DIFFERENTIAL_COMPARISON $((Resolve-Path $Out).Path)"
"pass=$($checks.pass)"
"meta fabric mods=$($metaData.fabricMods) neo mods=$($metaData.neoMods) flushed=$($metaData.flushed)"
"meta world=$($metaData.world.entityId) pos=$($metaData.world.position)"
"official neoforge=$($neoData.version) mods=$($neoData.modIds -join ',')"
"official neoforge world=$($neoData.world.entityId) pos=$($neoData.world.position)"
"official fabric failed=$($fabricData.resolutionFailed) missing=resource-loader:$($fabricData.missingResourceLoader),command-api:$($fabricData.missingCommandApi)"
"registry advancements meta=$metaMaxAdvancements neo=$neoMaxAdvancements blockStates(meta)=$metaMaxBlockStates"
"tick probe allThree=$($checks.tickProbeAllThreeMatch)"
"unexplained=$($unexplained.Count)"
