using System;
using System.Collections;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Text;
using System.Web.Script.Serialization;
using System.Windows.Forms;

[assembly: AssemblyTitle("ModWeft 安装器")]
[assembly: AssemblyDescription("把 ModWeft 安装到 Minecraft 版本配置")]
[assembly: AssemblyProduct("ModWeft")]
[assembly: AssemblyCompany("ModWeft")]
[assembly: AssemblyVersion("0.1.6.0")]
[assembly: AssemblyFileVersion("0.1.6.0")]
[assembly: AssemblyInformationalVersion("0.1.6")]

namespace ModWeftInstaller
{
    internal static class Program
    {
        [STAThread]
        private static void Main(string[] args)
        {
            if (Cli.IsCli(args))
            {
                Environment.ExitCode = Cli.Run(args);
                return;
            }

            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new InstallerForm());
        }
    }

    internal sealed class VersionItem
    {
        public string Id;
        public string Type;
        public string ReleaseTime;
        public string JsonPath;
        public string Directory;

        public override string ToString()
        {
            string kind = String.IsNullOrEmpty(Type) ? "version" : Type;
            return Id + "  ·  " + kind;
        }
    }

    internal sealed class InstallerEngine
    {
        public const string InstallerVersion = "0.1.6";
        private const string AgentResource = "ModWeftInstaller.Payload.mcbridge-agent.jar";
        private const string StubsResource = "ModWeftInstaller.Payload.mcbridge-stubs.jar";

        public readonly string GameDir;
        public string LastProfileId { get; private set; }

        public InstallerEngine(string gameDir)
        {
            if (String.IsNullOrWhiteSpace(gameDir))
            {
                gameDir = DefaultGameDir();
            }
            GameDir = Path.GetFullPath(gameDir);
        }

        public static string DefaultGameDir()
        {
            string env = Environment.GetEnvironmentVariable("MCBRIDGE_MC_DIR");
            if (!String.IsNullOrWhiteSpace(env))
            {
                return env;
            }

            string appData = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData),
                ".minecraft");
            if (HasVersions(appData))
            {
                return appData;
            }

            // PCL 等启动器常把 .minecraft 放在非系统盘；没有配置文件时做一次常见路径探测。
            string[] candidates = new string[]
            {
                "E:\\Minecraft\\.minecraft",
                "D:\\Minecraft\\.minecraft",
                "C:\\Minecraft\\.minecraft"
            };
            for (int i = 0; i < candidates.Length; i++)
            {
                if (HasVersions(candidates[i]))
                {
                    return candidates[i];
                }
            }
            return appData;
        }

        private static bool HasVersions(string gameDir)
        {
            try
            {
                if (!Directory.Exists(gameDir))
                {
                    return false;
                }
                string versions = Path.Combine(gameDir, "versions");
                if (!Directory.Exists(versions))
                {
                    return false;
                }
                string[] jsons = Directory.GetFiles(versions, "*.json", SearchOption.AllDirectories);
                return jsons.Length > 0;
            }
            catch
            {
                return false;
            }
        }

        public string VersionsDir
        {
            get { return Path.Combine(GameDir, "versions"); }
        }

        public string McbridgeDir
        {
            get { return Path.Combine(GameDir, "mcbridge"); }
        }

        public string ManifestPath
        {
            get { return Path.Combine(McbridgeDir, "install.json"); }
        }

        public List<VersionItem> FindVersions()
        {
            List<VersionItem> list = new List<VersionItem>();
            if (!Directory.Exists(VersionsDir))
            {
                return list;
            }

            string[] dirs = Directory.GetDirectories(VersionsDir);
            for (int i = 0; i < dirs.Length; i++)
            {
                string dir = dirs[i];
                string id = Path.GetFileName(dir);
                string json = Path.Combine(dir, id + ".json");
                if (!File.Exists(json))
                {
                    continue;
                }
                try
                {
                    Dictionary<string, object> data = Json.ReadObject(File.ReadAllText(json));
                    VersionItem item = new VersionItem();
                    item.Id = Json.Str(data, "id");
                    if (String.IsNullOrEmpty(item.Id))
                    {
                        item.Id = id;
                    }
                    item.Type = Json.Str(data, "type");
                    item.ReleaseTime = Json.Str(data, "releaseTime");
                    item.JsonPath = json;
                    item.Directory = dir;
                    list.Add(item);
                }
                catch
                {
                    // 损坏的版本 JSON 不阻塞其它版本；安装时会再次校验。
                }
            }

            list.Sort(delegate(VersionItem a, VersionItem b)
            {
                int byTime = String.Compare(b.ReleaseTime, a.ReleaseTime, StringComparison.Ordinal);
                if (byTime != 0)
                {
                    return byTime;
                }
                return String.Compare(a.Id, b.Id, StringComparison.OrdinalIgnoreCase);
            });
            return list;
        }

        public VersionItem FindVersion(string versionId)
        {
            List<VersionItem> versions = FindVersions();
            if (versions.Count == 0)
            {
                return null;
            }
            if (!String.IsNullOrWhiteSpace(versionId))
            {
                for (int i = 0; i < versions.Count; i++)
                {
                    if (String.Equals(versions[i].Id, versionId, StringComparison.OrdinalIgnoreCase))
                    {
                        return versions[i];
                    }
                }
                return null;
            }

            for (int i = 0; i < versions.Count; i++)
            {
                if (String.Equals(versions[i].Type, "release", StringComparison.OrdinalIgnoreCase))
                {
                    return versions[i];
                }
            }
            return versions[0];
        }

        public bool Install(string versionId, string modsDir, string profileId, out string log)
        {
            StringBuilder sb = new StringBuilder();
            try
            {
                if (!Directory.Exists(GameDir))
                {
                    throw new Exception("游戏目录不存在: " + GameDir);
                }
                VersionItem version = FindVersion(versionId);
                if (version == null)
                {
                    throw new Exception("找不到版本 " + (versionId ?? "(自动)") +
                                        "；请确认 " + VersionsDir + " 下有对应版本。");
                }
                if (String.IsNullOrWhiteSpace(modsDir))
                {
                    modsDir = Path.Combine(GameDir, "mods");
                }
                modsDir = Path.GetFullPath(modsDir);
                Directory.CreateDirectory(modsDir);

                string wantedProfile = String.IsNullOrWhiteSpace(profileId)
                    ? version.Id + "-modweft"
                    : SanitizeProfileId(profileId);
                if (String.Equals(wantedProfile, version.Id, StringComparison.OrdinalIgnoreCase))
                {
                    wantedProfile = version.Id + "-modweft";
                }

                string profileDir = Path.Combine(VersionsDir, wantedProfile);
                string profileJson = Path.Combine(profileDir, wantedProfile + ".json");
                string sourceJar = Path.Combine(version.Directory, version.Id + ".jar");
                string targetJar = Path.Combine(profileDir, wantedProfile + ".jar");
                if (!File.Exists(sourceJar))
                {
                    throw new Exception("版本 jar 不存在: " + sourceJar +
                                        "\n这个版本可能依赖 inheritsFrom，请先在启动器里补全版本文件。");
                }

                Directory.CreateDirectory(profileDir);
                if (File.Exists(profileJson))
                {
                    string backup = profileJson + ".modweft.bak";
                    if (!File.Exists(backup))
                    {
                        File.Copy(profileJson, backup, true);
                    }
                }

                Dictionary<string, object> data = Json.ReadObject(File.ReadAllText(version.JsonPath));
                data["id"] = wantedProfile;
                AddJavaAgent(data, Path.Combine(McbridgeDir, "mcbridge-agent.jar"), modsDir);

                // 先把内置 jar 落地，再写配置：任何一步失败都不会留下指向缺失 agent 的配置。
                Directory.CreateDirectory(McbridgeDir);
                ExtractResource(AgentResource, Path.Combine(McbridgeDir, "mcbridge-agent.jar"));
                ExtractResource(StubsResource, Path.Combine(McbridgeDir, "mcbridge-stubs.jar"));

                // 先复制 jar，再写 JSON：中途失败不会留下“有 JSON 没 jar”的半成品。
                CopyFile(sourceJar, targetJar);
                File.WriteAllText(profileJson, Json.Write(data), new UTF8Encoding(false));

                Dictionary<string, object> manifest = new Dictionary<string, object>();
                manifest["schema"] = 1;
                manifest["installerVersion"] = InstallerVersion;
                manifest["gameDir"] = GameDir;
                manifest["profileId"] = wantedProfile;
                manifest["sourceVersion"] = version.Id;
                manifest["modsDir"] = modsDir;
                manifest["agentJar"] = Path.Combine(McbridgeDir, "mcbridge-agent.jar");
                manifest["stubsJar"] = Path.Combine(McbridgeDir, "mcbridge-stubs.jar");
                manifest["installedAt"] = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss");
                File.WriteAllText(ManifestPath, Json.Write(manifest), new UTF8Encoding(false));
                LastProfileId = wantedProfile;

                sb.AppendLine("安装完成。");
                sb.AppendLine("  配置名  : " + wantedProfile);
                sb.AppendLine("  基础版本: " + version.Id);
                sb.AppendLine("  游戏目录: " + GameDir);
                sb.AppendLine("  模组目录: " + modsDir);
                sb.AppendLine("  配置 JSON: " + profileJson);
                sb.AppendLine("  agent   : " + Path.Combine(McbridgeDir, "mcbridge-agent.jar"));
                sb.AppendLine("  启动器里选择 “" + wantedProfile + "” 即可。原版 " + version.Id + " 不会被改动。");
                log = sb.ToString();
                return true;
            }
            catch (Exception ex)
            {
                sb.AppendLine("安装失败: " + ex.Message);
                log = sb.ToString();
                return false;
            }
        }

        public bool Verify(string profileId, out string log)
        {
            StringBuilder sb = new StringBuilder();
            try
            {
                Dictionary<string, object> manifest = ReadManifest();
                if (String.IsNullOrWhiteSpace(profileId))
                {
                    profileId = manifest == null ? null : Json.Str(manifest, "profileId");
                }
                if (String.IsNullOrWhiteSpace(profileId))
                {
                    throw new Exception("没有安装记录，无法确定要检查哪个配置。");
                }

                string profileJson = Path.Combine(VersionsDir, profileId, profileId + ".json");
                string agent = Path.Combine(McbridgeDir, "mcbridge-agent.jar");
                string stubs = Path.Combine(McbridgeDir, "mcbridge-stubs.jar");
                bool ok = true;
                sb.AppendLine("检查配置: " + profileId);
                ok &= CheckFile(profileJson, "配置 JSON", sb);
                ok &= CheckFile(agent, "agent jar", sb);
                ok &= CheckFile(stubs, "stubs jar", sb);

                if (File.Exists(profileJson))
                {
                    Dictionary<string, object> data = Json.ReadObject(File.ReadAllText(profileJson));
                    string agentArg = FindJavaAgent(data);
                    if (agentArg == null)
                    {
                        ok = false;
                        sb.AppendLine("  [FAIL] 配置里没有 ModWeft 的 -javaagent");
                    }
                    else
                    {
                        sb.AppendLine("  [OK]   " + agentArg);
                    }
                }

                sb.AppendLine(ok ? "检查通过。" : "检查发现问题，请重新安装。");
                log = sb.ToString();
                return ok;
            }
            catch (Exception ex)
            {
                sb.AppendLine("检查失败: " + ex.Message);
                log = sb.ToString();
                return false;
            }
        }

        public bool Uninstall(string profileId, out string log)
        {
            StringBuilder sb = new StringBuilder();
            try
            {
                Dictionary<string, object> manifest = ReadManifest();
                if (String.IsNullOrWhiteSpace(profileId) && manifest != null)
                {
                    profileId = Json.Str(manifest, "profileId");
                }
                if (String.IsNullOrWhiteSpace(profileId))
                {
                    throw new Exception("没有安装记录，无法确定要卸载哪个配置。");
                }

                string profileJson = Path.Combine(VersionsDir, profileId, profileId + ".json");
                if (File.Exists(profileJson))
                {
                    Dictionary<string, object> data = Json.ReadObject(File.ReadAllText(profileJson));
                    if (RemoveJavaAgent(data))
                    {
                        File.WriteAllText(profileJson, Json.Write(data), new UTF8Encoding(false));
                        sb.AppendLine("已从配置 " + profileId + " 移除 -javaagent。");
                    }
                    else
                    {
                        sb.AppendLine("配置里没有找到 -javaagent，跳过。");
                    }
                }
                else
                {
                    sb.AppendLine("配置 JSON 不存在: " + profileJson);
                }

                DeleteIfExists(Path.Combine(McbridgeDir, "mcbridge-agent.jar"), sb);
                DeleteIfExists(Path.Combine(McbridgeDir, "mcbridge-stubs.jar"), sb);
                DeleteIfExists(ManifestPath, sb);
                sb.AppendLine("已卸载 ModWeft。版本配置和模组目录保留。");
                log = sb.ToString();
                return true;
            }
            catch (Exception ex)
            {
                sb.AppendLine("卸载失败: " + ex.Message);
                log = sb.ToString();
                return false;
            }
        }

        public Dictionary<string, object> ReadManifest()
        {
            if (!File.Exists(ManifestPath))
            {
                return null;
            }
            return Json.ReadObject(File.ReadAllText(ManifestPath));
        }

        private static bool CheckFile(string path, string label, StringBuilder sb)
        {
            if (File.Exists(path))
            {
                FileInfo info = new FileInfo(path);
                sb.AppendLine("  [OK]   " + label + "  " + info.Length + " B");
                return true;
            }
            sb.AppendLine("  [FAIL] " + label + " 不存在: " + path);
            return false;
        }

        private static void DeleteIfExists(string path, StringBuilder sb)
        {
            try
            {
                if (File.Exists(path))
                {
                    File.Delete(path);
                    sb.AppendLine("已删除 " + path);
                }
            }
            catch (Exception ex)
            {
                sb.AppendLine("删除失败 " + path + ": " + ex.Message);
            }
        }

        private static string SanitizeProfileId(string value)
        {
            char[] bad = Path.GetInvalidFileNameChars();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < value.Length; i++)
            {
                bool replace = false;
                for (int j = 0; j < bad.Length; j++)
                {
                    if (value[i] == bad[j])
                    {
                        replace = true;
                        break;
                    }
                }
                sb.Append(replace ? '-' : value[i]);
            }
            string result = sb.ToString().Trim();
            return String.IsNullOrEmpty(result) ? "modweft" : result;
        }

        private static void CopyFile(string source, string target)
        {
            string temp = target + ".tmp-" + Guid.NewGuid().ToString("N");
            try
            {
                File.Copy(source, temp, true);
                if (File.Exists(target))
                {
                    File.Delete(target);
                }
                File.Move(temp, target);
            }
            catch (IOException ex)
            {
                throw new Exception("无法写入 " + target +
                                    "。请先关闭正在运行的 Minecraft 再试。\n" + ex.Message);
            }
            finally
            {
                try
                {
                    if (File.Exists(temp))
                    {
                        File.Delete(temp);
                    }
                }
                catch
                {
                }
            }
        }

        private static void ExtractResource(string name, string target)
        {
            using (Stream input = Assembly.GetExecutingAssembly().GetManifestResourceStream(name))
            {
                if (input == null)
                {
                    throw new Exception("安装器缺少内置文件: " + name);
                }
                string temp = target + ".tmp-" + Guid.NewGuid().ToString("N");
                try
                {
                    using (FileStream output = new FileStream(temp, FileMode.Create, FileAccess.Write, FileShare.None))
                    {
                        input.CopyTo(output);
                    }
                    if (File.Exists(target))
                    {
                        File.Delete(target);
                    }
                    File.Move(temp, target);
                }
                catch (IOException ex)
                {
                    throw new Exception("无法写入 " + target +
                                        "。请先关闭正在运行的 Minecraft 再试。\n" + ex.Message);
                }
                finally
                {
                    try
                    {
                        if (File.Exists(temp))
                        {
                            File.Delete(temp);
                        }
                    }
                    catch
                    {
                    }
                }
            }
        }

        private static void AddJavaAgent(Dictionary<string, object> data, string agentJar, string modsDir)
        {
            object argumentsObject;
            if (!data.TryGetValue("arguments", out argumentsObject))
            {
                throw new Exception("该版本没有 arguments 字段，只支持 1.13+ / 26.3 的版本 JSON。");
            }
            Dictionary<string, object> arguments = argumentsObject as Dictionary<string, object>;
            if (arguments == null)
            {
                throw new Exception("版本 JSON 的 arguments 不是对象，无法写入 JVM 参数。");
            }

            List<object> jvm = new List<object>();
            object jvmObject;
            if (arguments.TryGetValue("jvm", out jvmObject))
            {
                IList source = jvmObject as IList;
                if (source != null)
                {
                    for (int i = 0; i < source.Count; i++)
                    {
                        jvm.Add(source[i]);
                    }
                }
            }
            for (int i = jvm.Count - 1; i >= 0; i--)
            {
                if (IsJavaAgentEntry(jvm[i]))
                {
                    jvm.RemoveAt(i);
                }
            }

            string agent = "-javaagent:" + Path.GetFullPath(agentJar) + "=" + Path.GetFullPath(modsDir);
            jvm.Add(agent);
            arguments["jvm"] = jvm.ToArray();
        }

        private static string FindJavaAgent(Dictionary<string, object> data)
        {
            Dictionary<string, object> arguments = Json.Obj(data, "arguments");
            if (arguments == null)
            {
                return null;
            }
            IList jvm = arguments["jvm"] as IList;
            if (jvm == null)
            {
                return null;
            }
            for (int i = 0; i < jvm.Count; i++)
            {
                string value = EntryString(jvm[i]);
                if (value != null && value.StartsWith("-javaagent:", StringComparison.OrdinalIgnoreCase) &&
                    value.IndexOf("mcbridge-agent", StringComparison.OrdinalIgnoreCase) >= 0)
                {
                    return value;
                }
            }
            return null;
        }

        private static bool RemoveJavaAgent(Dictionary<string, object> data)
        {
            Dictionary<string, object> arguments = Json.Obj(data, "arguments");
            if (arguments == null)
            {
                return false;
            }
            IList jvm = arguments["jvm"] as IList;
            if (jvm == null)
            {
                return false;
            }

            List<object> kept = new List<object>();
            bool removed = false;
            for (int i = 0; i < jvm.Count; i++)
            {
                if (IsJavaAgentEntry(jvm[i]))
                {
                    removed = true;
                }
                else
                {
                    kept.Add(jvm[i]);
                }
            }
            if (removed)
            {
                // JavaScriptSerializer 反序列化出来的是定长数组，不能直接 RemoveAt。
                arguments["jvm"] = kept.ToArray();
            }
            return removed;
        }

        private static bool IsJavaAgentEntry(object value)
        {
            string text = EntryString(value);
            return text != null &&
                   text.StartsWith("-javaagent:", StringComparison.OrdinalIgnoreCase) &&
                   text.IndexOf("mcbridge-agent", StringComparison.OrdinalIgnoreCase) >= 0;
        }

        private static string EntryString(object value)
        {
            string direct = value as string;
            if (direct != null)
            {
                return direct;
            }
            Dictionary<string, object> map = value as Dictionary<string, object>;
            if (map == null)
            {
                return null;
            }
            object nested;
            if (!map.TryGetValue("value", out nested))
            {
                return null;
            }
            string text = nested as string;
            if (text != null)
            {
                return text;
            }
            IList list = nested as IList;
            if (list != null)
            {
                for (int i = 0; i < list.Count; i++)
                {
                    string item = list[i] as string;
                    if (item != null && item.IndexOf("mcbridge-agent", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        return item;
                    }
                }
            }
            return null;
        }
    }

    internal static class Json
    {
        public static Dictionary<string, object> ReadObject(string text)
        {
            JavaScriptSerializer serializer = NewSerializer();
            object value = serializer.DeserializeObject(text);
            Dictionary<string, object> map = value as Dictionary<string, object>;
            if (map == null)
            {
                throw new Exception("JSON 根节点不是对象");
            }
            return map;
        }

        public static string Write(object value)
        {
            return NewSerializer().Serialize(value);
        }

        public static string Str(Dictionary<string, object> map, string key)
        {
            if (map == null)
            {
                return null;
            }
            object value;
            if (!map.TryGetValue(key, out value))
            {
                return null;
            }
            return value as string;
        }

        public static Dictionary<string, object> Obj(Dictionary<string, object> map, string key)
        {
            if (map == null)
            {
                return null;
            }
            object value;
            if (!map.TryGetValue(key, out value))
            {
                return null;
            }
            return value as Dictionary<string, object>;
        }

        private static JavaScriptSerializer NewSerializer()
        {
            JavaScriptSerializer serializer = new JavaScriptSerializer();
            serializer.MaxJsonLength = Int32.MaxValue;
            serializer.RecursionLimit = 512;
            return serializer;
        }
    }

    internal sealed class InstallerForm : Form
    {
        private readonly TextBox gameBox;
        private readonly ComboBox versionBox;
        private readonly TextBox modsBox;
        private readonly TextBox profileBox;
        private readonly TextBox logBox;
        private readonly Label statusLabel;
        private readonly Button installButton;
        private readonly Button verifyButton;
        private readonly Button uninstallButton;

        public InstallerForm()
        {
            Text = "ModWeft 安装器";
            ClientSize = new Size(760, 650);
            MinimumSize = new Size(760, 650);
            MaximumSize = new Size(760, 650);
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(245, 247, 250);
            Font = new Font("Segoe UI", 9f);

            Panel header = new Panel();
            header.Bounds = new Rectangle(0, 0, 760, 92);
            header.BackColor = Color.FromArgb(17, 24, 39);
            Controls.Add(header);

            Label mark = new Label();
            mark.Text = "MW";
            mark.ForeColor = Color.White;
            mark.BackColor = Color.FromArgb(22, 163, 74);
            mark.Font = new Font("Segoe UI", 13f, FontStyle.Bold);
            mark.TextAlign = ContentAlignment.MiddleCenter;
            mark.Bounds = new Rectangle(28, 22, 56, 48);
            header.Controls.Add(mark);

            Label title = new Label();
            title.Text = "ModWeft 安装器";
            title.ForeColor = Color.White;
            title.Font = new Font("Segoe UI", 17f, FontStyle.Bold);
            title.Bounds = new Rectangle(100, 18, 400, 32);
            header.Controls.Add(title);

            Label subtitle = new Label();
            subtitle.Text = "把 Fabric / Forge / NeoForge 模组接进同一个 Minecraft 进程";
            subtitle.ForeColor = Color.FromArgb(156, 163, 175);
            subtitle.Font = new Font("Segoe UI", 9f);
            subtitle.Bounds = new Rectangle(102, 52, 600, 20);
            header.Controls.Add(subtitle);

            Label gameLabel = MakeLabel("Minecraft 游戏目录", 32, 116);
            Controls.Add(gameLabel);
            gameBox = MakeTextBox(32, 140, 590);
            Controls.Add(gameBox);
            Button gameBrowse = MakeButton("浏览…", 632, 138, 92);
            gameBrowse.Click += delegate { BrowseGame(); };
            Controls.Add(gameBrowse);

            Label versionLabel = MakeLabel("要安装的版本", 32, 184);
            Controls.Add(versionLabel);
            versionBox = new ComboBox();
            versionBox.Bounds = new Rectangle(32, 208, 330, 28);
            versionBox.DropDownStyle = ComboBoxStyle.DropDownList;
            versionBox.Font = new Font("Segoe UI", 9.5f);
            versionBox.SelectedIndexChanged += delegate { OnVersionChanged(); };
            Controls.Add(versionBox);
            Button refresh = MakeButton("刷新", 374, 206, 74);
            refresh.Click += delegate { ReloadVersions(); };
            Controls.Add(refresh);

            GroupBox profileGroup = new GroupBox();
            profileGroup.Text = "新配置名";
            profileGroup.ForeColor = Color.FromArgb(55, 65, 81);
            profileGroup.Bounds = new Rectangle(462, 174, 270, 70);
            Controls.Add(profileGroup);
            profileBox = MakeTextBox(8, 34, 254);
            profileGroup.Controls.Add(profileBox);
            Label profileHint = MakeLabel("默认 <版本>-modweft", 470, 248);
            profileHint.ForeColor = Color.FromArgb(107, 114, 128);
            profileHint.Font = new Font("Segoe UI", 8f);
            Controls.Add(profileHint);

            Label modsLabel = MakeLabel("模组目录", 32, 262);
            Controls.Add(modsLabel);
            modsBox = MakeTextBox(32, 286, 590);
            Controls.Add(modsBox);
            Button modsBrowse = MakeButton("浏览…", 632, 284, 92);
            modsBrowse.Click += delegate { BrowseMods(); };
            Controls.Add(modsBrowse);

            installButton = MakePrimaryButton("安装 ModWeft", 32, 334, 156);
            installButton.Click += delegate { DoInstall(); };
            Controls.Add(installButton);

            verifyButton = MakeButton("检查安装", 198, 334, 104);
            verifyButton.Click += delegate { DoVerify(); };
            Controls.Add(verifyButton);

            uninstallButton = MakeButton("卸载", 312, 334, 82);
            uninstallButton.Click += delegate { DoUninstall(); };
            Controls.Add(uninstallButton);

            Button openButton = MakeButton("打开版本目录", 404, 334, 116);
            openButton.Click += delegate { OpenVersions(); };
            Controls.Add(openButton);

            statusLabel = new Label();
            statusLabel.Text = "选择游戏目录和版本，然后点“安装 ModWeft”。";
            statusLabel.ForeColor = Color.FromArgb(75, 85, 99);
            statusLabel.Bounds = new Rectangle(32, 382, 692, 22);
            Controls.Add(statusLabel);

            logBox = new TextBox();
            logBox.Bounds = new Rectangle(32, 410, 692, 174);
            logBox.Multiline = true;
            logBox.ReadOnly = true;
            logBox.ScrollBars = ScrollBars.Vertical;
            logBox.BackColor = Color.White;
            logBox.ForeColor = Color.FromArgb(31, 41, 55);
            logBox.Font = new Font("Consolas", 9f);
            logBox.BorderStyle = BorderStyle.FixedSingle;
            Controls.Add(logBox);

            Label footer = new Label();
            footer.Text = "安装器只创建新的版本配置，不会修改原版配置；卸载会保留模组和配置。";
            footer.ForeColor = Color.FromArgb(107, 114, 128);
            footer.Font = new Font("Segoe UI", 8.5f);
            footer.Bounds = new Rectangle(32, 590, 692, 20);
            Controls.Add(footer);

            string envDir = InstallerEngine.DefaultGameDir();
            gameBox.Text = envDir;
            modsBox.Text = Path.Combine(envDir, "mods");
            Load += delegate
            {
                ReloadVersions();
                LoadInstalledProfile();
            };
        }

        private void LoadInstalledProfile()
        {
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                Dictionary<string, object> manifest = engine.ReadManifest();
                string profile = manifest == null ? null : Json.Str(manifest, "profileId");
                if (!String.IsNullOrWhiteSpace(profile) &&
                    File.Exists(Path.Combine(engine.VersionsDir, profile, profile + ".json")))
                {
                    profileBox.Text = profile;
                    SetStatus("检测到已安装配置 “" + profile + "”，可直接检查或卸载。", false);
                }
            }
            catch
            {
            }
        }

        private static Label MakeLabel(string text, int x, int y)
        {
            Label label = new Label();
            label.Text = text;
            label.Bounds = new Rectangle(x, y, 660, 20);
            label.ForeColor = Color.FromArgb(55, 65, 81);
            label.Font = new Font("Segoe UI", 9f, FontStyle.Bold);
            return label;
        }

        private static TextBox MakeTextBox(int x, int y, int width)
        {
            TextBox box = new TextBox();
            box.Bounds = new Rectangle(x, y, width, 26);
            box.Font = new Font("Segoe UI", 9.5f);
            box.BorderStyle = BorderStyle.FixedSingle;
            return box;
        }

        private static Button MakeButton(string text, int x, int y, int width)
        {
            Button button = new Button();
            button.Text = text;
            button.Bounds = new Rectangle(x, y, width, 30);
            button.FlatStyle = FlatStyle.Flat;
            button.FlatAppearance.BorderColor = Color.FromArgb(209, 213, 219);
            button.BackColor = Color.White;
            button.ForeColor = Color.FromArgb(31, 41, 55);
            return button;
        }

        private static Button MakePrimaryButton(string text, int x, int y, int width)
        {
            Button button = MakeButton(text, x, y, width);
            button.BackColor = Color.FromArgb(22, 163, 74);
            button.ForeColor = Color.White;
            button.FlatAppearance.BorderColor = Color.FromArgb(22, 163, 74);
            button.Font = new Font("Segoe UI", 9f, FontStyle.Bold);
            return button;
        }

        private void BrowseGame()
        {
            using (FolderBrowserDialog dialog = new FolderBrowserDialog())
            {
                dialog.Description = "选择 .minecraft 游戏目录";
                dialog.SelectedPath = gameBox.Text;
                if (dialog.ShowDialog(this) == DialogResult.OK)
                {
                    gameBox.Text = dialog.SelectedPath;
                    modsBox.Text = Path.Combine(dialog.SelectedPath, "mods");
                    ReloadVersions();
                }
            }
        }

        private void BrowseMods()
        {
            using (FolderBrowserDialog dialog = new FolderBrowserDialog())
            {
                dialog.Description = "选择要加载的模组目录";
                dialog.SelectedPath = modsBox.Text;
                if (dialog.ShowDialog(this) == DialogResult.OK)
                {
                    modsBox.Text = dialog.SelectedPath;
                }
            }
        }

        private void ReloadVersions()
        {
            versionBox.Items.Clear();
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                List<VersionItem> versions = engine.FindVersions();
                for (int i = 0; i < versions.Count; i++)
                {
                    versionBox.Items.Add(versions[i]);
                }
                if (versionBox.Items.Count == 0)
                {
                    SetStatus("没有找到版本；请确认这是正确的 .minecraft 目录。", true);
                    return;
                }
                int selected = 0;
                for (int i = 0; i < versions.Count; i++)
                {
                    if (String.Equals(versions[i].Id, "26.3", StringComparison.OrdinalIgnoreCase))
                    {
                        selected = i;
                        break;
                    }
                }
                versionBox.SelectedIndex = selected;
                SetStatus("找到 " + versions.Count + " 个版本。", false);
            }
            catch (Exception ex)
            {
                SetStatus("读取版本失败: " + ex.Message, true);
            }
        }

        private void OnVersionChanged()
        {
            VersionItem item = versionBox.SelectedItem as VersionItem;
            if (item != null && (String.IsNullOrWhiteSpace(profileBox.Text) ||
                                 profileBox.Text.EndsWith("-modweft", StringComparison.OrdinalIgnoreCase)))
            {
                profileBox.Text = item.Id + "-modweft";
            }
        }

        private void DoInstall()
        {
            VersionItem item = versionBox.SelectedItem as VersionItem;
            if (item == null)
            {
                MessageBox.Show(this, "请先选择一个版本。", "ModWeft 安装器", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                return;
            }
            SetBusy(true);
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                string log;
                bool ok = engine.Install(item.Id, modsBox.Text, profileBox.Text, out log);
                AppendLog(log);
                if (ok)
                {
                    profileBox.Text = engine.LastProfileId;
                }
                SetStatus(ok ? "安装完成，可以在启动器里选择新配置。" : "安装失败，请看下方日志。", !ok);
                if (ok)
                {
                    MessageBox.Show(this,
                        "安装完成。\n\n在启动器里选择配置 “" + profileBox.Text + "” 启动即可。\n原版 " + item.Id + " 保持不变。",
                        "ModWeft 安装器", MessageBoxButtons.OK, MessageBoxIcon.Information);
                }
            }
            finally
            {
                SetBusy(false);
            }
        }

        private void DoVerify()
        {
            SetBusy(true);
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                string log;
                bool ok = engine.Verify(null, out log);
                AppendLog(log);
                SetStatus(ok ? "检查通过。" : "检查发现问题。", !ok);
            }
            finally
            {
                SetBusy(false);
            }
        }

        private void DoUninstall()
        {
            if (MessageBox.Show(this,
                    "卸载只会移除 ModWeft 的 -javaagent 和 mcbridge 文件。\n版本配置与模组目录会保留。继续吗？",
                    "卸载 ModWeft", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes)
            {
                return;
            }
            SetBusy(true);
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                string log;
                bool ok = engine.Uninstall(null, out log);
                AppendLog(log);
                SetStatus(ok ? "卸载完成。" : "卸载失败，请看下方日志。", !ok);
            }
            finally
            {
                SetBusy(false);
            }
        }

        private void OpenVersions()
        {
            try
            {
                InstallerEngine engine = new InstallerEngine(gameBox.Text);
                if (Directory.Exists(engine.VersionsDir))
                {
                    System.Diagnostics.Process.Start("explorer.exe", engine.VersionsDir);
                }
                else
                {
                    SetStatus("版本目录不存在。", true);
                }
            }
            catch (Exception ex)
            {
                SetStatus("打开目录失败: " + ex.Message, true);
            }
        }

        private void SetBusy(bool busy)
        {
            installButton.Enabled = !busy;
            verifyButton.Enabled = !busy;
            uninstallButton.Enabled = !busy;
            Cursor = busy ? Cursors.WaitCursor : Cursors.Default;
            Application.DoEvents();
        }

        private void SetStatus(string text, bool error)
        {
            statusLabel.Text = text;
            statusLabel.ForeColor = error ? Color.FromArgb(185, 28, 28) : Color.FromArgb(21, 128, 61);
        }

        private void AppendLog(string text)
        {
            if (String.IsNullOrEmpty(text))
            {
                return;
            }
            logBox.AppendText(text.Replace("\n", Environment.NewLine));
            if (!logBox.Text.EndsWith(Environment.NewLine))
            {
                logBox.AppendText(Environment.NewLine);
            }
        }
    }

    internal static class Cli
    {
        public static bool IsCli(string[] args)
        {
            for (int i = 0; i < args.Length; i++)
            {
                if (String.Equals(args[i], "--cli", StringComparison.OrdinalIgnoreCase) ||
                    String.Equals(args[i], "--install", StringComparison.OrdinalIgnoreCase) ||
                    String.Equals(args[i], "--uninstall", StringComparison.OrdinalIgnoreCase))
                {
                    return true;
                }
            }
            return false;
        }

        public static int Run(string[] args)
        {
            Dictionary<string, string> options = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            bool uninstall = false;
            bool verify = false;
            for (int i = 0; i < args.Length; i++)
            {
                string key = args[i];
                if (String.Equals(key, "--uninstall", StringComparison.OrdinalIgnoreCase))
                {
                    uninstall = true;
                    continue;
                }
                if (String.Equals(key, "--verify", StringComparison.OrdinalIgnoreCase))
                {
                    verify = true;
                    continue;
                }
                if (key.StartsWith("--", StringComparison.Ordinal) && i + 1 < args.Length &&
                    !args[i + 1].StartsWith("--", StringComparison.Ordinal))
                {
                    options[key.Substring(2)] = args[i + 1];
                    i++;
                }
            }

            string gameDir = Get(options, "game-dir", InstallerEngine.DefaultGameDir());
            string version = Get(options, "version", null);
            string modsDir = Get(options, "mods-dir", Path.Combine(gameDir, "mods"));
            string profile = Get(options, "profile", version == null ? null : version + "-modweft");
            StringBuilder output = new StringBuilder();
            bool ok;
            try
            {
                InstallerEngine engine = new InstallerEngine(gameDir);
                string log;
                if (uninstall)
                {
                    ok = engine.Uninstall(profile, out log);
                }
                else if (verify)
                {
                    ok = engine.Verify(profile, out log);
                }
                else
                {
                    if (String.IsNullOrWhiteSpace(version))
                    {
                        VersionItem item = engine.FindVersion(null);
                        if (item == null)
                        {
                            throw new Exception("没有可用版本，请用 --version 指定。");
                        }
                        version = item.Id;
                    }
                    ok = engine.Install(version, modsDir, profile, out log);
                }
                output.Append(log);
            }
            catch (Exception ex)
            {
                ok = false;
                output.AppendLine("失败: " + ex.Message);
            }

            string logPath = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "installer-last.log");
            try
            {
                File.WriteAllText(logPath, output.ToString(), new UTF8Encoding(false));
            }
            catch
            {
            }
            return ok ? 0 : 1;
        }

        private static string Get(Dictionary<string, string> options, string key, string fallback)
        {
            string value;
            return options.TryGetValue(key, out value) ? value : fallback;
        }
    }
}
