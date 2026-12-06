param(
    [switch]$SkipAgentBuild
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (-not (Test-Path $csc)) {
    throw "找不到 .NET Framework 4.x 的 csc.exe：$csc"
}

if (-not $SkipAgentBuild) {
    & pwsh -NoProfile -File (Join-Path $root "build.ps1")
    if ($LASTEXITCODE -ne 0) {
        throw "agent 构建失败"
    }
}

$agent = Join-Path $root "out\jars\mcbridge-agent.jar"
$stubs = Join-Path $root "out\jars\mcbridge-stubs.jar"
if (-not (Test-Path $agent) -or -not (Test-Path $stubs)) {
    throw "缺少构建产物：$agent / $stubs"
}

$outDir = Join-Path $root "out\installer"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$exe = Join-Path $outDir "ModWeftInstaller.exe"

$fw = Split-Path -Parent $csc
$args = @(
    "/nologo",
    "/target:winexe",
    "/platform:anycpu",
    "/optimize+",
    "/codepage:65001",
    "/out:$exe",
    "/win32icon:$(Join-Path $PSScriptRoot 'app.ico')",
    "/r:System.dll",
    "/r:System.Core.dll",
    "/r:System.Drawing.dll",
    "/r:System.Windows.Forms.dll",
    "/r:$(Join-Path $fw 'System.Web.Extensions.dll')",
    "/resource:$agent,ModWeftInstaller.Payload.mcbridge-agent.jar",
    "/resource:$stubs,ModWeftInstaller.Payload.mcbridge-stubs.jar",
    (Join-Path $PSScriptRoot "Program.cs")
)

& $csc @args
if ($LASTEXITCODE -ne 0) {
    throw "安装器编译失败"
}

Write-Host "安装器: $exe"
Get-Item $exe | Select-Object Name, Length, LastWriteTime
(Get-FileHash $exe -Algorithm SHA256).Hash
