param(
    [string]$VersionId = '26.3-Fabric',
    [string]$TestDir = 'E:\Minecraft\.minecraft\versions\26.3-Fabric\fabric-mixed6',
    [string]$SourceDir = 'E:\Minecraft\.minecraft\versions\26.3\mods-mixed6',
    [string]$FabricApi = 'E:\Minecraft\.minecraft\versions\26.3\mods\fabric-api-0.167.0+26.3.jar'
)
$ErrorActionPreference = 'Stop'

$mods = Join-Path $TestDir 'mods'
New-Item -ItemType Directory -Force -Path $mods | Out-Null

Get-ChildItem -LiteralPath $SourceDir -Filter '*.jar' | ForEach-Object {
    Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $mods $_.Name) -Force
}
Copy-Item -LiteralPath $FabricApi -Destination (Join-Path $mods (Split-Path -Leaf $FabricApi)) -Force

Get-ChildItem -LiteralPath $mods | Select-Object Name, Length
