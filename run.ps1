# 运行实验。classpath 只放 driver，其余全部靠运行时构造的类加载器层次。
#   .\run.ps1          两阶段启动（正确做法）
#   .\run.ps1 -Naive   一步式启动（反面演示，会丢补丁）
param(
    [switch]$Naive
)

$ErrorActionPreference = "Stop"

# 让 PowerShell 按 UTF-8 解码子进程输出，避免中文乱码
$OutputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$root = $PSScriptRoot
$javaArgs = @(
    "-Dstdout.encoding=UTF-8",
    "-Dstderr.encoding=UTF-8",
    "-cp", (Join-Path $root "out\driver"),
    "mcbridge.Driver",
    $root
)
if ($Naive) { $javaArgs += "naive" }

& java @javaArgs
exit $LASTEXITCODE
