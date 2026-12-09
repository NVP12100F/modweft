param(
    [string]$VersionId = '26.3-NeoForge_26.3.0.119',
    [string]$Log = 'E:\Minecraft\.minecraft\versions\26.3-NeoForge_26.3.0.119\neo-launch.log',
    [string]$GameDir = ''
)
$ErrorActionPreference = 'Stop'
$root = 'E:\Minecraft\.minecraft'
$versionDir = Join-Path $root "versions\$VersionId"
if (-not $GameDir) { $GameDir = $versionDir }
$profilePath = Join-Path $versionDir "$VersionId.json"
$baseProfilePath = Join-Path $root 'versions\26.3\26.3.json'
$base = Get-Content $baseProfilePath -Raw | ConvertFrom-Json
$neo = Get-Content $profilePath -Raw | ConvertFrom-Json

function Test-Allowed($lib) {
    if (-not $lib.rules) { return $true }
    $allowed = $false
    foreach ($rule in $lib.rules) {
        $matches = $true
        if ($rule.os) {
            if ($rule.os.name -and $rule.os.name -ne 'windows') { $matches = $false }
            if ($rule.os.arch -and $rule.os.arch -ne 'x86_64') { $matches = $false }
        }
        if ($rule.features) { $matches = $false }
        if (-not $matches) { continue }
        if ($rule.action -eq 'allow') { $allowed = $true }
        elseif ($rule.action -eq 'disallow') { $allowed = $false }
    }
    return $allowed
}

function Resolve-LibPath($lib) {
    if ($lib.downloads -and $lib.downloads.artifact -and $lib.downloads.artifact.path) {
        return Join-Path $root "libraries\$($lib.downloads.artifact.path)"
    }
    $parts = $lib.name.Split(':')
    if ($parts.Count -lt 3) { return $null }
    $group = $parts[0].Replace('.', '\')
    $artifact = $parts[1]
    $ver = $parts[2]
    $classifier = if ($parts.Count -ge 4) { '-' + $parts[3] } else { '' }
    return Join-Path $root "libraries\$group\$artifact\$ver\$artifact-$ver$classifier.jar"
}

$classpath = [System.Collections.Generic.List[string]]::new()
$seen = [System.Collections.Generic.HashSet[string]]::new()
$missing = [System.Collections.Generic.List[string]]::new()
function Add-Jar($path) {
    if (-not $path) { return }
    if (-not (Test-Path -LiteralPath $path)) { $missing.Add($path); return }
    $full = (Resolve-Path -LiteralPath $path).Path
    if ($seen.Add($full)) { $classpath.Add($full) }
}
foreach ($lib in $base.libraries) {
    if (-not (Test-Allowed $lib)) { continue }
    Add-Jar (Resolve-LibPath $lib)
}
foreach ($lib in $neo.libraries) {
    if (-not (Test-Allowed $lib)) { continue }
    Add-Jar (Resolve-LibPath $lib)
}
Add-Jar (Join-Path $versionDir "$VersionId.jar")
if ($missing.Count -gt 0) {
    $missing | ForEach-Object { "MISSING $_" }
    throw "NeoForge classpath has $($missing.Count) missing artifact(s)"
}

$natives = Join-Path $root 'versions\26.3\26.3-natives'
$java = 'C:\Users\朱洪毅\AppData\Roaming\.minecraft\runtime\java-runtime-epsilon\bin\java.exe'
$cp = $classpath -join ';'
if ($cp.Length -gt 30000) { throw "classpath too long: $($cp.Length)" }

$javaArgs = @(
    '-Xms2G', '-Xmx4G',
    '-XX:+UseCompactObjectHeaders', '-XX:+AlwaysPreTouch', '-XX:+UseStringDeduplication',
    '-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump',
    '-XX:StackShadowPages=32',
    '--enable-native-access=ALL-UNNAMED',
    '--add-exports', 'java.base/jdk.internal.misc=ALL-UNNAMED',
    "-Djava.library.path=$natives\java",
    "-Djna.tmpdir=$natives\jna",
    "-Dorg.lwjgl.system.SharedLibraryExtractPath=$natives\lwjgl",
    "-Dio.netty.native.workdir=$natives\netty",
    '-Dminecraft.launcher.brand=PCL', '-Dminecraft.launcher.version=408',
    '-cp', $cp,
    '-Djava.net.preferIPv6Addresses=system',
    "-DlibraryDirectory=$root\libraries",
    '--add-opens', 'java.base/java.lang.invoke=ALL-UNNAMED',
    '--add-exports', 'jdk.naming.dns/com.sun.jndi.dns=java.naming',
    '-Dstdout.encoding=utf-8', '-Dstderr.encoding=utf-8',
    'net.neoforged.fml.startup.Client',
    '--username', 'SuperPlayer',
    '--version', $VersionId,
    '--gameDir', $GameDir,
    '--assetsDir', (Join-Path $root 'assets'),
    '--assetIndex', '34',
    '--uuid', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--accessToken', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--clientId', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--xuid', '00000FFFFFFFFFFFFFFFFFFFFFF35A79',
    '--versionType', 'release',
    '--width', '854', '--height', '480',
    '--fml.neoForgeVersion', '26.3.0.119',
    '--fml.mcVersion', '26.3',
    '--fml.neoFormVersion', '1'
)

Remove-Item -LiteralPath $Log, "$Log.err" -Force -ErrorAction SilentlyContinue
$argFile = Join-Path $versionDir 'neo-launch.args'
$javaArgs | Set-Content -LiteralPath $argFile -Encoding UTF8
$p = Start-Process -FilePath $java -ArgumentList "@$argFile" -WorkingDirectory $GameDir `
    -RedirectStandardOutput $Log -RedirectStandardError "$Log.err" -PassThru -WindowStyle Minimized
"neo_pid=$($p.Id)"
"argfile=$argFile"
"classpath_jars=$($classpath.Count)"
"classpath_chars=$($cp.Length)"
