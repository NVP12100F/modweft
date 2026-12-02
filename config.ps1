# 公共路径配置。所有脚本都 dot-source 这个文件。
#
# 默认值对应开发机布局；换机器时不用改脚本，设环境变量即可：
#   MCBRIDGE_MC_DIR       .minecraft 目录
#   MCBRIDGE_MC_VERSION   目标版本号（默认 26.3）
#   MCBRIDGE_JDK_BIN      放 java.exe / javac.exe 的目录
#   MCBRIDGE_PYTHON       python 可执行文件（默认 python）

$RepoRoot   = $PSScriptRoot
$McDir      = if ($env:MCBRIDGE_MC_DIR)     { $env:MCBRIDGE_MC_DIR }     else { 'E:\Minecraft\.minecraft' }
$McVersion  = if ($env:MCBRIDGE_MC_VERSION) { $env:MCBRIDGE_MC_VERSION } else { '26.3' }
$JdkBin     = if ($env:MCBRIDGE_JDK_BIN)    { $env:MCBRIDGE_JDK_BIN }    else { 'E:\java26\bin' }
$Python     = if ($env:MCBRIDGE_PYTHON)     { $env:MCBRIDGE_PYTHON }     else { 'python' }

$AgentJar   = Join-Path $RepoRoot 'out\jars\mcbridge-agent.jar'
$StubJar    = Join-Path $RepoRoot 'out\jars\mcbridge-stubs.jar'
$Launcher   = Join-Path $RepoRoot 'launcher\crossloader.py'
$ResultsDir = Join-Path $RepoRoot 'results'
