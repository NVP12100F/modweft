# ModWeft 安装器

Windows 单文件安装器，把 `mcbridge-agent.jar` / `mcbridge-stubs.jar` 安装到 `<gameDir>\mcbridge\`，并创建一个新的 Minecraft 版本配置。

## 它做什么

- 扫描 `<gameDir>\versions\*\*.json`，列出可安装的版本
- 新建 `<版本>-modweft` 配置，不修改原版配置
- 把 `-javaagent:<gameDir>\mcbridge\mcbridge-agent.jar=<modsDir>` 写入新配置的 `arguments.jvm`
- 复制源版本的 jar 到新配置目录
- 写 `<gameDir>\mcbridge\install.json` 安装清单
- 检查安装 / 卸载：卸载只移除 javaagent 和 mcbridge 文件，保留版本配置与模组

## 使用

双击 `ModWeftInstaller.exe`：

1. 选择 `.minecraft` 游戏目录
2. 选择要安装的版本（例如 `26.3`）
3. 选择模组目录（默认 `<gameDir>\mods`）
4. 点“安装 ModWeft”
5. 在启动器里选择新配置 `<版本>-modweft` 启动

安装器会优先读取环境变量 `MCBRIDGE_MC_DIR` 作为默认游戏目录；否则查找 `%APPDATA%\.minecraft`，再探测 `E:\Minecraft\.minecraft` 等常见路径。

## CLI

同一 exe 支持命令行，便于自动化测试：

```powershell
.\ModWeftInstaller.exe --cli --install `
  --game-dir "E:\Minecraft\.minecraft" `
  --version "26.3" `
  --profile "26.3-modweft" `
  --mods-dir "E:\Minecraft\.minecraft\mods"

.\ModWeftInstaller.exe --cli --verify --game-dir "E:\Minecraft\.minecraft" --profile "26.3-modweft"
.\ModWeftInstaller.exe --cli --uninstall --game-dir "E:\Minecraft\.minecraft" --profile "26.3-modweft"
```

退出码：`0` 成功，`1` 失败；日志写到 exe 同目录的 `installer-last.log`。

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
