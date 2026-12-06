# ModWeft 安装器

Windows 单文件安装器，把 `mcbridge-agent.jar` / `mcbridge-stubs.jar` 安装到 `<gameDir>\mcbridge\`，并直接修改原版版本配置。

## 它做什么

- 扫描 `<gameDir>\versions\*\*.json`，列出可修改的版本
- 直接修改目标原版 JSON（默认 `26.3`），不新建 `<版本>-modweft` 配置，也不复制版本 jar
- 首次安装前把原 JSON 备份为 `<版本>.json.modweft.bak`；已有备份不覆盖
- 移除旧的 `mcbridge-agent` javaagent 和 `-Dmcbridge.gameDir`，再写入新的：
  - `-Dmcbridge.gameDir=<gameDir>`
  - `-javaagent:<gameDir>\mcbridge\mcbridge-agent.jar=<modsDir>`
- 写 `<gameDir>\mcbridge\install.json` 安装清单（schema 2）
- 检查安装 / 卸载：卸载移除 javaagent、`-Dmcbridge.gameDir` 和 `mcbridge` 下的 agent/stubs/清单，保留原版版本配置与模组

## 使用

双击 `ModWeftInstaller.exe`：

1. 选择 `.minecraft` 游戏目录
2. 选择要修改的原版版本（默认 `26.3`）
3. 选择模组目录（默认 `<gameDir>\mods`）
4. 点“安装 ModWeft”
5. 在启动器里直接选原版 `26.3` 启动

安装器会优先读取环境变量 `MCBRIDGE_MC_DIR` 作为默认游戏目录；否则查找 `%APPDATA%\.minecraft`，再探测 `E:\Minecraft\.minecraft` 等常见路径。

## CLI

同一 exe 支持命令行，便于自动化测试：

```powershell
.\ModWeftInstaller.exe --cli --install `
  --game-dir "E:\Minecraft\.minecraft" `
  --version "26.3" `
  --mods-dir "E:\Minecraft\.minecraft\mods"

.\ModWeftInstaller.exe --cli --verify --game-dir "E:\Minecraft\.minecraft" --version "26.3"
.\ModWeftInstaller.exe --cli --uninstall --game-dir "E:\Minecraft\.minecraft"
```

`--verify` / `--uninstall` 可以不带 `--version`，从 `mcbridge\install.json` 读取已安装版本。退出码：`0` 成功，`1` 失败；日志写到 exe 同目录的 `installer-last.log`。

## 构建

需要 .NET Framework 4.x 的 `csc.exe`，不需要 `dotnet`：

```powershell
pwsh -NoProfile -File .\installer\build.ps1
```

默认会先跑仓库根目录的 `build.ps1` 构建 agent；只重编安装器时：

```powershell
pwsh -NoProfile -File .\installer\build.ps1 -SkipAgentBuild
```

产物：`out\installer\ModWeftInstaller.exe`。agent 与 stubs 作为嵌入资源打进 exe，分发时只需要这一个文件。
