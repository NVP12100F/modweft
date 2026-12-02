#!/usr/bin/env python3
"""
selftest.py —— 不联网、不玩游戏，只造数据验证核心逻辑

覆盖三件事：
  1. 四套模组元数据格式能否被正确归属（Fabric / Forge / NeoForge / 旧版 Forge）
  2. 版本约束求值是否符合各加载器的语义
  3. version json 的继承合并、classpath 组装、module path 分隔符修复是否正确

跑法: python selftest.py
"""

from __future__ import annotations

import json
import platform
import sys
import tempfile
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).parent))

from mcx import launch, mavenver, meta, scan  # noqa: E402

PASS = 0
FAIL = 0


def check(name: str, cond: bool, detail: str = "") -> None:
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"  [通过] {name}")
    else:
        FAIL += 1
        print(f"  [失败] {name}" + (f"  <- {detail}" if detail else ""))


def make_jar(path: Path, entries: dict[str, str | bytes]) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as zf:
        for name, content in entries.items():
            zf.writestr(name, content.encode("utf-8") if isinstance(content, str) else content)
    return path


# ------------------------------------------------------------------ 造模组

FABRIC_JSON = json.dumps({
    "schemaVersion": 1,
    "id": "examplefabric",
    "version": "1.2.0",
    "name": "Example Fabric Mod",
    "description": "test",
    "environment": "*",
    "depends": {"minecraft": ">=1.20.1 <1.21", "fabricloader": ">=0.15.0"},
})

FORGE_TOML = '''
modLoader="javafml"
loaderVersion="[47,)"
license="MIT"
[[mods]]
modId="exampleforge"
version="1.0.0"
displayName="Example Forge Mod"
description="test"
[[dependencies.exampleforge]]
modId="forge"
mandatory=true
versionRange="[47.1.0,)"
ordering="NONE"
side="BOTH"
[[dependencies.exampleforge]]
modId="minecraft"
mandatory=true
versionRange="[1.20.1,1.21)"
ordering="NONE"
side="BOTH"
'''

NEO_TOML = '''
modLoader="javafml"
loaderVersion="[1,)"
[[mods]]
modId="exampleneo"
version="2.5.0"
displayName="Example Neo Mod"
[[dependencies.exampleneo]]
modId="neoforge"
type="required"
versionRange="[21.1,)"
[[dependencies.exampleneo]]
modId="minecraft"
type="required"
versionRange="[1.21.1,1.21.2)"
'''

LEGACY_INFO = json.dumps([{
    "modid": "examplelegacy", "name": "Example Legacy", "version": "1.0",
    "mcversion": "1.12.2", "authorList": ["tester"], "dependencies": ["forge"],
}])

# 故意写成非标准 TOML：反斜杠未转义会让 tomllib 报错，触发宽松解析
BAD_TOML = '''
[[mods]]
modId="badtomlmod"
version="1.0"
displayName="C:\\Users\\test"
[[dependencies.badtomlmod]]
modId="minecraft"
versionRange="[1.19,1.20)"
'''


def build_mod_dir(root: Path, kinds: list[str]) -> Path:
    d = root / "mods"
    d.mkdir(parents=True, exist_ok=True)
    for k in kinds:
        if k == "fabric":
            make_jar(d / "example-fabric-1.2.0.jar", {
                "fabric.mod.json": FABRIC_JSON,
                "META-INF/MANIFEST.MF": "Manifest-Version: 1.0\n",
            })
        elif k == "forge":
            make_jar(d / "example-forge-1.0.0.jar", {"META-INF/mods.toml": FORGE_TOML})
        elif k == "neoforge":
            make_jar(d / "example-neo-2.5.0.jar", {"META-INF/neoforge.mods.toml": NEO_TOML})
        elif k == "legacy":
            make_jar(d / "example-legacy-1.0.jar", {"mcmod.info": LEGACY_INFO})
        elif k == "badtoml":
            make_jar(d / "badtomlmod-1.0.jar", {"META-INF/mods.toml": BAD_TOML})
        elif k == "pack":
            make_jar(d / "some-resourcepack.zip", {
                "pack.mcmeta": json.dumps({"pack": {"pack_format": 15, "description": "x"}}),
            })
        elif k == "junk":
            (d / "notajar.txt").write_text("hello", encoding="utf-8")
    return d


# --------------------------------------------------------------- 版本求值测试

def test_versions() -> None:
    print("\n[1] 版本约束求值")
    check("Maven 区间命中", mavenver.satisfies("1.20.4", "[1.20.1,1.21)", "maven"))
    check("Maven 区间上界排除", not mavenver.satisfies("1.21", "[1.20.1,1.21)", "maven"))
    check("Maven 开区间下界", not mavenver.satisfies("1.20.1", "(1.20.1,1.21)", "maven"))
    check("Maven 单边下界", mavenver.satisfies("47.3.0", "[47.1.0,)", "maven"))
    check("Maven 精确锁定", mavenver.satisfies("1.20.1", "[1.20.1]", "maven"))

    check("Fabric 小于上界", mavenver.satisfies("1.20.4", ">=1.20.1 <1.21", "fabric"))
    check("Fabric 上界排除", not mavenver.satisfies("1.21", ">=1.20.1 <1.21", "fabric"))
    check("Fabric 波浪号", mavenver.satisfies("1.20.9", "~1.20.1", "fabric")
          and not mavenver.satisfies("1.21", "~1.20.1", "fabric"))
    check("Fabric 脱字号", mavenver.satisfies("1.21.5", "^1.20", "fabric")
          and not mavenver.satisfies("2.0", "^1.20", "fabric"))
    check("Fabric 通配", mavenver.satisfies("1.20.2", "1.20.x", "fabric")
          and not mavenver.satisfies("1.21.1", "1.20.x", "fabric"))
    check("Fabric 或运算", mavenver.satisfies("1.19.2", ">=1.20 || 1.19.2", "fabric"))

    check("预发布版小于正式版", mavenver.compare("1.20.1-pre1", "1.20.1") < 0)
    check("补丁号排序", mavenver.compare("1.20.2", "1.20.10") < 0)
    check("两段与三段相等", mavenver.compare("1.20", "1.20.0") == 0)


# --------------------------------------------------------------- 元数据归属测试

def test_metadata(root: Path) -> None:
    print("\n[2] 模组元数据归属")

    d = build_mod_dir(root / "single", ["fabric"])
    f = meta.inspect_jar(d / "example-fabric-1.2.0.jar")
    check("Fabric 判定", f.loader == "fabric", f.loader)
    check("Fabric modid", f.primary.modid == "examplefabric")
    check("Fabric MC 约束", f.primary.mc_spec == ">=1.20.1 <1.21", str(f.primary.mc_spec))

    d = build_mod_dir(root / "single2", ["forge"])
    f = meta.inspect_jar(d / "example-forge-1.0.0.jar")
    check("Forge 判定", f.loader == "forge", f.loader)
    check("Forge MC 范围", f.primary.mc_spec == "[1.20.1,1.21)", str(f.primary.mc_spec))
    check("Forge 强制依赖被记录",
          any(x.modid == "forge" and x.mandatory for x in f.primary.dependencies))

    d = build_mod_dir(root / "single3", ["neoforge"])
    f = meta.inspect_jar(d / "example-neo-2.5.0.jar")
    check("NeoForge 判定", f.loader == "neoforge", f.loader)

    d = build_mod_dir(root / "single4", ["legacy"])
    f = meta.inspect_jar(d / "example-legacy-1.0.jar")
    check("旧版 Forge 判定", f.loader == "legacyforge", f.loader)

    d = build_mod_dir(root / "single5", ["badtoml"])
    f = meta.inspect_jar(d / "badtomlmod-1.0.jar")
    check("非标准 TOML 仍能识别", f.loader == "forge" and f.primary.modid == "badtomlmod",
          f"{f.loader}/{f.primary.modid if f.primary else ''}")

    d = build_mod_dir(root / "single6", ["pack"])
    f = meta.inspect_jar(d / "some-resourcepack.zip")
    check("资源包不算模组", f.loader == "resourcepack", f.loader)


# --------------------------------------------------------------- 扫描分析测试

def test_scan(root: Path) -> None:
    print("\n[3] 目录扫描与分析")

    d = build_mod_dir(root / "mixed", ["fabric", "forge", "pack"])
    res = scan.scan(d)
    check("混装被识别为错误",
          any(i.code == "mixed-loaders" and i.level == "error" for i in res.issues))
    check("资源包不计入模组数", res.mod_count == 2, str(res.mod_count))

    d2 = build_mod_dir(root / "pure", ["forge", "forge"])
    # 再造一个不同 modid 的 forge 模组，避免重复 id 干扰
    make_jar(d2 / "another-forge.jar", {
        "META-INF/mods.toml": FORGE_TOML.replace("exampleforge", "otherforge"),
    })
    res2 = scan.scan(d2)
    check("纯 Forge 目录无混装告警",
          not any(i.code == "mixed-loaders" for i in res2.issues))
    check("同加载器多模组正常计数", res2.mod_count == 2, str(res2.mod_count))
    check("推出可用 MC 版本", "1.20.1" in res2.mc_suggestions or "1.20.4" in res2.mc_suggestions,
          str(res2.mc_suggestions))

    d3 = build_mod_dir(root / "dup", ["forge"])
    make_jar(d3 / "same-mod-newer.jar", {"META-INF/mods.toml": FORGE_TOML.replace('"1.0.0"', '"1.5.0"')})
    res3 = scan.scan(d3)
    check("重复 modid 被发现",
          any(i.code == "duplicate-modid" for i in res3.issues))

    d4 = build_mod_dir(root / "nodep", ["forge"])
    toml = FORGE_TOML.replace(
        "[[dependencies.exampleforge]]\nmodId=\"forge\"",
        "[[dependencies.exampleforge]]\nmodId=\"curios\"\nmandatory=true\nversionRange=\"[1.0,)\"\n\n"
        "[[dependencies.exampleforge]]\nmodId=\"forge\"",
        1,
    )
    make_jar(d4 / "needs-curios.jar", {"META-INF/mods.toml": toml})
    res4 = scan.scan(d4)
    check("缺失前置被报告",
          any(i.code == "missing-dep" and "curios" in i.message for i in res4.issues))


# ---------------------------------------------------------------- 启动参数测试

def _write_version(game: Path, vid: str, data: dict, with_jar: bool = False) -> None:
    d = game / "versions" / vid
    d.mkdir(parents=True, exist_ok=True)
    (d / f"{vid}.json").write_text(json.dumps(data, indent=2), encoding="utf-8")
    if with_jar:
        (d / f"{vid}.jar").write_bytes(b"PK\x05\x06" + b"\x00" * 18)


def _touch_lib(game: Path, rel: str) -> None:
    p = game / "libraries" / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    if not p.exists():
        p.write_bytes(b"")


VANILLA = {
    "id": "1.20.1",
    "type": "release",
    "mainClass": "net.minecraft.client.main.Main",
    "assets": "5",
    "assetIndex": {"id": "5"},
    "javaVersion": {"majorVersion": 17},
    "arguments": {
        "game": [
            "--username", "${auth_player_name}",
            "--version", "${version_name}",
            "--gameDir", "${game_directory}",
            "--assetsDir", "${assets_root}",
            "--assetIndex", "${assets_index_name}",
            "--uuid", "${auth_uuid}",
            "--accessToken", "${auth_access_token}",
            "--userType", "${user_type}",
            "--versionType", "${version_type}",
        ],
        "jvm": [
            {"rules": [{"action": "allow", "os": {"name": "osx"}}], "value": ["-XstartOnFirstThread"]},
            "-XX:+UseG1GC",
            "-Djava.library.path=${natives_directory}",
            "-cp", "${classpath}",
        ],
    },
    "libraries": [
        {"name": "com.mojang:logging:1.1.1",
         "downloads": {"artifact": {"path": "com/mojang/logging/1.1.1/logging-1.1.1.jar",
                                    "url": "https://libraries.minecraft.net/com/mojang/logging/1.1.1/logging-1.1.1.jar"}}},
        {"name": "org.lwjgl:lwjgl:3.3.1",
         "natives": {"windows": "natives-windows", "linux": "natives-linux", "osx": "natives-macos"},
         "downloads": {"classifiers": {
             "natives-windows": {"path": "org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1-natives-windows.jar",
                                 "url": "https://libraries.minecraft.net/org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1-natives-windows.jar"}}}},
    ],
}

FABRIC_PROFILE = {
    "id": "fabric-loader-0.16.9-1.20.1",
    "inheritsFrom": "1.20.1",
    "mainClass": "net.fabricmc.loader.impl.launch.knot.KnotClient",
    "arguments": {"game": [], "jvm": ["-DFabricMcEmu= net.minecraft.client.main.Main "]},
    "libraries": [{"name": "net.fabricmc:fabric-loader:0.16.9", "url": "https://maven.fabricmc.net/"}],
}

FORGE_PROFILE = {
    "id": "forge-1.20.1-47.3.0",
    "inheritsFrom": "1.20.1",
    "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
    "arguments": {
        "game": ["--launchTarget", "forgeclient", "--fml.forgeVersion", "47.3.0"],
        "jvm": [
            "-DlibraryDirectory=${library_directory}",
            "-p", "${library_directory}/cpw/mods/bootstraplauncher/1.1.2/bootstraplauncher-1.1.2.jar:"
                  "${library_directory}/cpw/mods/securejarhandler/2.1.10/securejarhandler-2.1.10.jar",
            "--add-modules", "ALL-MODULE-PATH",
        ],
    },
    "libraries": [
        {"name": "cpw.mods:bootstraplauncher:1.1.2", "url": "https://maven.minecraftforge.net/"},
        {"name": "cpw.mods:securejarhandler:2.1.10", "url": "https://maven.minecraftforge.net/"},
    ],
}


def test_launch() -> None:
    print("\n[4] 启动参数组装")
    with tempfile.TemporaryDirectory() as td:
        game = Path(td)
        _write_version(game, "1.20.1", VANILLA, with_jar=True)
        _write_version(game, "fabric-loader-0.16.9-1.20.1", FABRIC_PROFILE)
        _write_version(game, "forge-1.20.1-47.3.0", FORGE_PROFILE)

        _touch_lib(game, "com/mojang/logging/1.1.1/logging-1.1.1.jar")
        _touch_lib(game, "org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1.jar")
        _touch_lib(game, "net/fabricmc/fabric-loader/0.16.9/fabric-loader-0.16.9.jar")
        _touch_lib(game, "cpw/mods/bootstraplauncher/1.1.2/bootstraplauncher-1.1.2.jar")
        _touch_lib(game, "cpw/mods/securejarhandler/2.1.10/securejarhandler-2.1.10.jar")

        # natives 用真 zip，验证解压
        nat = game / "libraries" / "org/lwjgl/lwjgl/3.3.1/lwjgl-3.3.1-natives-windows.jar"
        nat.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(nat, "w") as zf:
            zf.writestr("lwjgl.dll", b"fake-dll")
            zf.writestr("META-INF/MANIFEST.MF", b"x")

        # --- Fabric
        argv, rv, missing = launch.build(game, "fabric-loader-0.16.9-1.20.1",
                                         username="Steve", java="java")
        check("Fabric 主类被继承链末端的子版本覆盖",
              rv.main_class.endswith("KnotClient"), rv.main_class)
        check("Fabric 继承了原版 game 参数", "--username" in argv and "Steve" in argv)
        check("Fabric 自己的 jvm 参数也在", any("FabricMcEmu" in a for a in argv))
        check("Fabric 无缺失文件", not missing, str(missing[:2]))

        # --- Forge
        argv2, rv2, missing2 = launch.build(game, "forge-1.20.1-47.3.0",
                                            username="Steve", java="java")
        check("Forge 主类正确", rv2.main_class == "cpw.mods.bootstraplauncher.BootstrapLauncher")
        check("Forge --launchTarget 存在", "--launchTarget" in argv2)
        check("Forge 保留原版 --username", "--username" in argv2, "arguments 被误当成覆盖")

        idx = argv2.index("-p") + 1
        check("module path 分隔符已本地化",
              (";" in argv2[idx]) if launch.os_name() == "windows" else (":" in argv2[idx]),
              argv2[idx][:80])
        check("module path 仍是两个 jar",
              "bootstraplauncher-1.1.2.jar" in argv2[idx]
              and "securejarhandler-2.1.10.jar" in argv2[idx])

        cp_idx = argv2.index("-cp") + 1
        check("classpath 含客户端主 jar",
              "1.20.1.jar" in argv2[cp_idx], argv2[cp_idx][:120])
        check("classpath 含原版库与加载器库",
              "logging-1.1.1.jar" in argv2[cp_idx] and "bootstraplauncher" in argv2[cp_idx])
        check("natives 已解压",
              (game / "natives" / "forge-1.20.1-47.3.0" / "lwjgl.dll").exists())
        check("Forge 无缺失文件", not missing2, str(missing2[:2]))

        # --- 缺失检测
        (game / "libraries" / "com/mojang/logging/1.1.1/logging-1.1.1.jar").unlink()
        _a, _r, miss3 = launch.build(game, "forge-1.20.1-47.3.0", java="java")
        check("缺失库被列出", any("logging" in str(p) for p in miss3), str(miss3[:3]))

    # 26.x 的 default-user-jvm 用 os.versionRange 让 ZGC 与 G1 互斥。
    # 早期实现只看 os.name，两条规则同时通过 → 两套 GC 参数一起进命令行，
    # JVM 直接报 "Multiple garbage collectors selected"（真启动时踩到）。
    def hw_allowed(rng: dict) -> bool:
        return launch._rule_matches(
            {"action": "allow", "os": {"name": launch.os_name(), "versionRange": rng}}
        )

    check(
        "同一边界上 min/max 规则不会同时成立",
        not (hw_allowed({"min": "10.0.17134"}) and hw_allowed({"max": "10.0.17134"})),
        f"platform.version()={platform.version()}",
    )
    if launch.os_name() == "windows":
        check("高于下界的版本被 min 规则接受", hw_allowed({"min": "10.0.17134"}), platform.version())
        check("低于上界的版本被 max 规则拒绝", not hw_allowed({"max": "10.0.17134"}), platform.version())


# ------------------------------------------------------------------------ main

def main() -> int:
    print("CrossLoader 自测")
    test_versions()
    with tempfile.TemporaryDirectory() as td:
        test_metadata(Path(td))
        test_scan(Path(td))
    test_launch()

    print(f"\n结果: {PASS} 项通过, {FAIL} 项失败")
    return 0 if FAIL == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
