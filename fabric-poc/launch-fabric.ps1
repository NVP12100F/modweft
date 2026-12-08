param([switch]$WithAgent, [string]$AgentJar = '', [string]$ModsDir = '')
$ErrorActionPreference = 'Stop'
$root = 'E:\Minecraft\.minecraft'
$versionId = 'fabric-loader-0.20.1-26.3'
$versionDir = Join-Path $root "versions\$versionId"
$baseJson = Get-Content (Join-Path $root 'versions\26.3\26.3.json') -Raw | ConvertFrom-Json
$fabricJson = Get-Content (Join-Path $versionDir "$versionId.json") -Raw | ConvertFrom-Json

function Test-LibraryAllowed($lib) {
    if (-not $lib.rules) { return $true }
    $allowed = $false
    foreach ($rule in $lib.rules) {
        $osName = $null
        if ($rule.os) { $osName = $rule.os.name }
        $matches = (-not $osName) -or ($osName -eq 'windows')
        if (-not $matches) { continue }
        if ($rule.action -eq 'allow') { $allowed = $true }
        elseif ($rule.action -eq 'disallow') { $allowed = $false }
    }
    return $allowed
}

function Resolve-MavenPath($name) {
    $parts = $name.Split(':')
    if ($parts.Count -lt 3) { return $null }
    $group = $parts[0].Replace('.', '\')
    $artifact = $parts[1]
    $ver = $parts[2]
    $classifier = if ($parts.Count -ge 4) { '-' + $parts[3] } else { '' }
    return Join-Path $root "libraries\$group\$artifact\$ver\$artifact-$ver$classifier.jar"
}

$classpath = New-Object System.Collections.Generic.List[string]
$seen = New-Object System.Collections.Generic.HashSet[string]
function Add-Jar($path) {
    if ($path -and (Test-Path -LiteralPath $path) -and $seen.Add($path)) {
        $classpath.Add($path)
    }
}

foreach ($lib in $baseJson.libraries) {
    if (-not (Test-LibraryAllowed $lib)) { continue }
    if ($lib.downloads -and $lib.downloads.artifact -and $lib.downloads.artifact.path) {
        Add-Jar (Join-Path $root "libraries\$($lib.downloads.artifact.path)")
    }
}
foreach ($lib in $fabricJson.libraries) {
    Add-Jar (Resolve-MavenPath $lib.name)
}
Add-Jar (Join-Path $root 'versions\26.3\26.3.jar')

$natives = Join-Path $root 'versions\26.3\26.3-natives'
$java = 'C:\Users\朱洪毅\AppData\Roaming\.minecraft\runtime\java-runtime-epsilon\bin\java.exe'
$args = @(
    '-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump',
    '-XX:StackShadowPages=32',
    '--enable-native-access=ALL-UNNAMED',
    '--add-exports', 'java.base/jdk.internal.misc=ALL-UNNAMED',
    "-Djava.library.path=$natives\java",
    "-Djna.tmpdir=$natives\jna",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$natives\lwjgl",
    "-Dio.netty.native.workdir=$natives\netty",
    '-Dminecraft.launcher.brand=PCL',
    '-Dminecraft.launcher.version=408',
    '-XX:+UnlockDiagnosticVMOptions',
    '-XX:-UseBASE64Intrinsics',
    '-Xmx2252m',
    '-XX:+UnlockExperimentalVMOptions',
    '-XX:+UseCompactObjectHeaders',
    '-XX:+UseG1GC',
    '-XX:G1NewSizePercent=20',
    '-XX:G1ReservePercent=20',
    '-XX:G1HeapRegionSize=32M',
    '-XX:MaxGCPauseMillis=50',
    '-XX:+PerfDisableSharedMem',
    '-XX:MinHeapFreeRatio=25',
    '-XX:MaxHeapFreeRatio=40',
    '-Dlog4j2.formatMsgNoLookups=true',
    '-Dstdout.encoding=utf-8',
    '-Dstderr.encoding=utf-8',
    $(if ($ModsDir) { "-Dfabric.modsFolder=$ModsDir" } else { '-Dfabric.modsFolder=' + (Join-Path $root 'versions\26.3\mods') }),
    '-cp', ($classpath -join ';'),
    'net.fabricmc.loader.impl.launch.knot.KnotClient',
    '--username', 'SuperPlayer',
    '--version', $versionId,
    '--gameDir', 'E:\Minecraft\.minecraft\versions\26.3',
    '--assetsDir', 'E:\Minecraft\.minecraft\assets',
    '--assetIndex', '34',
    '--uuid', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--accessToken', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--clientId', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--xuid', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--versionType', 'Fabric',
    '--width', '854',
    '--height', '480'
)

if ($WithAgent) {
    if (-not $AgentJar) {
        # Fabric 配置只能用不含 ASM/Mixin 的最小 bootstrap agent。
        # 完整 mcbridge-agent.jar 会被 JVM 追加到 system classpath，触发 Fabric 的 duplicate ASM。
        $AgentJar = Join-Path (Split-Path $PSScriptRoot -Parent) 'out\jars\mcbridge-fabric-bootstrap.jar'
    }
    if ((Split-Path $AgentJar -Leaf) -eq 'mcbridge-agent.jar') {
        throw 'mcbridge-agent.jar 包含 shaded ASM，不能作为 Fabric 的 -javaagent；请使用 mcbridge-fabric-bootstrap.jar'
    }
    $args = @("-javaagent:$AgentJar=$root\versions\26.3\mods") + $args
}

$tag = if ($WithAgent) { '-agent' } else { '' }
$log = "C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\fabric-poc\fabric-launch$tag.log"
$err = "C:\Users\朱洪毅\Doubao\chats\2026-11-22\new-chat-1\modweft\fabric-poc\fabric-launch$tag.err.log"
Remove-Item -LiteralPath $log, $err -Force -ErrorAction SilentlyContinue
$p = Start-Process -FilePath $java -ArgumentList $args -WorkingDirectory $versionDir -RedirectStandardOutput $log -RedirectStandardError $err -PassThru -WindowStyle Minimized
"fabric_pid=$($p.Id)"
"classpath_jars=$($classpath.Count)"
