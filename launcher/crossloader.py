#!/usr/bin/env python3
"""
CrossLoader —— 一个入口，加载 Forge / Fabric / NeoForge 三种模组

    crossloader scan    <mods 目录>              看清这堆 mod 是谁家的
    crossloader auto    <mods 目录>              自动选加载器并启动
    crossloader install <加载器> <MC 版本>        装加载器
    crossloader launch  <版本 ID>                直接启动某个已装实例
    crossloader list                            列出已安装的实例
    crossloader split   <mods 目录>              按加载器把 jar 分到子目录

设计前提：三种加载器无法共存于同一个 JVM（都要接管主类入口和类转换），
所以"统一加载"的合理解释是——一个入口，按目录里模组的实际归属，分派到
与之匹配的那个加载器实例。
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import sys
from collections import Counter
from pathlib import Path

from mcx import install, launch, mavenver, meta, scan
from mcx.scan import LOADER_LABEL

REAL_LOADERS = ("fabric", "quilt", "forge", "neoforge", "legacyforge")

# 旧版 Forge 只能配老版本，别让用户拿 1.12 的模组去装 1.20 的 Forge
LEGACY_RANGE = ("1.1", "1.12.2")


def default_game_dir() -> Path:
    if os.environ.get("APPDATA"):
        return Path(os.environ["APPDATA"]) / ".minecraft"
    return Path.home() / ".minecraft"


def _loader_family(loader: str) -> str:
    return "fabric" if loader == "quilt" else loader


# ------------------------------------------------------------------- 决策

def build_plan(res: scan.ScanResult, forced_loader: str | None, forced_mc: str | None) -> dict:
    """从扫描结果推出"该装哪个加载器 + 哪个 MC 版本"。"""
    real = [f for f in res.files if f.loader in REAL_LOADERS]
    if not real:
        return {"error": "这个目录里没有可识别的模组"}

    counts = Counter(_loader_family(f.loader) for f in real)

    if forced_loader:
        family = _loader_family(forced_loader)
        if family not in counts:
            return {
                "error": f"指定了 {forced_loader}，但目录里没有该体系的模组"
                         f"（实际有: {', '.join(counts) or '无'}）"
            }
        chosen = forced_loader
    else:
        if len(counts) > 1:
            detail = "，".join(f"{LOADER_LABEL[k]} {v} 个" for k, v in counts.most_common())
            return {
                "error": "目录里混装了多个加载器体系的模组（" + detail + "）。"
                         "它们不能一起加载，请先用 `split` 拆开，或加 --loader 明确指定要跑哪一个。",
                "counts": dict(counts),
            }
        family = counts.most_common(1)[0][0]
        chosen = next(f.loader for f in real if _loader_family(f.loader) == family)

    mc = forced_mc
    if not mc:
        if res.mc_suggestions:
            mc = res.mc_suggestions[-1]
        else:
            return {"error": "无法从模组声明中推断 Minecraft 版本，请用 --mc 指定"}

    picked = [f for f in real if _loader_family(f.loader) == _loader_family(chosen)]
    ignored = [f for f in real if _loader_family(f.loader) != _loader_family(chosen)]

    if chosen == "legacyforge":
        if mavenver.compare(mc, LEGACY_RANGE[1]) > 0:
            return {"error": f"{mc} 不能用旧版 Forge 体系加载，最高只到 {LEGACY_RANGE[1]}"}

    # 该 MC 版本下是否有模组声明不兼容
    bad = []
    for f in picked:
        for m in f.mods:
            if m.mc_spec and not mavenver.satisfies(mc, m.mc_spec, m.mc_scheme):
                bad.append(f"{f.name} 要求 MC {m.mc_spec}")
    return {
        "loader": chosen,
        "mc": mc,
        "mods": picked,
        "ignored": ignored,
        "warnings": bad,
    }


# --------------------------------------------------------------- 子命令实现

def cmd_scan(args) -> int:
    res = scan.scan(Path(args.mods))
    print(scan.render(res))

    plan = build_plan(res, args.loader, args.mc)
    print("建议:")
    if "error" in plan:
        print("  " + plan["error"])
    else:
        print(f"  加载器: {LOADER_LABEL[plan['loader']]}")
        print(f"  Minecraft: {plan['mc']}")
        if plan["ignored"]:
            print(f"  会被忽略: {', '.join(f.name for f in plan['ignored'])}")
        for w in plan["warnings"]:
            print(f"  [警告] {w}")
    if args.json:
        print(json.dumps({
            "files": [
                {"path": str(f.path), "loader": f.loader, "error": f.error,
                 "mods": [{"id": m.modid, "version": m.version, "name": m.name,
                           "mc": m.mc_spec} for m in f.mods]}
                for f in res.files
            ],
            "plan": {
                "loader": plan.get("loader"),
                "mc": plan.get("mc"),
                "error": plan.get("error"),
                "warnings": plan.get("warnings", []),
            },
            "issues": [{"level": i.level, "code": i.code, "message": i.message} for i in res.issues],
        }, indent=2, ensure_ascii=False))
    return 0 if "error" not in plan else 2


def cmd_auto(args) -> int:
    mods_dir = Path(args.mods).expanduser()
    game_dir = Path(args.game_dir).expanduser()
    res = scan.scan(mods_dir)
    print(scan.render(res))

    plan = build_plan(res, args.loader, args.mc)
    if "error" in plan:
        print("无法继续: " + plan["error"])
        return 2

    loader, mc = plan["loader"], plan["mc"]
    print(f"计划: 用 {LOADER_LABEL[loader]} 加载 {len(plan['mods'])} 个模组，Minecraft {mc}")
    for w in plan["warnings"]:
        print(f"  [警告] {w}")
    if plan["ignored"]:
        print(f"  [提示] 另有 {len(plan['ignored'])} 个其他加载器体系的模组不会被加载")

    if not args.yes:
        print("\n这是预演（未做任何改动）。确认无误后加 --yes 执行安装与启动。")
        return 0

    print("\n[1/3] 安装原版与加载器 ...")
    try:
        version_id = install.install_loader(game_dir, loader, mc)
    except install.InstallError as exc:
        print(f"安装失败: {exc}")
        return 1
    print(f"  版本 ID: {version_id}")

    print("[2/3] 组装启动参数 ...")
    argv, rv, missing = launch.build(
        game_dir, version_id,
        username=args.username,
        java=args.java,
        max_memory=args.memory,
    )
    if missing:
        print(f"  缺少 {len(missing)} 个文件，尝试下载 ...")
        try:
            install.fetch_libraries(game_dir, rv)
        except install.InstallError as exc:
            print(f"  库补齐失败: {exc}")
        argv, rv, missing = launch.build(
            game_dir, version_id, username=args.username,
            java=args.java, max_memory=args.memory,
        )
    if missing:
        print(f"  仍缺 {len(missing)} 个文件，前三个:")
        for p in missing[:3]:
            print(f"    {p}")
        print("  提示: 资源文件(assets)体积很大，可用 `install-vanilla` 单独拉取。")

    print("[3/3] 启动游戏")
    if args.dry_run:
        print("  " + " ".join(argv))
        return 0
    try:
        proc = launch.run(argv, game_dir, wait=False)
    except OSError as exc:
        print(f"  启动失败: {exc}")
        return 1
    print(f"  已启动，PID {proc.pid}。游戏日志会出现在 {game_dir / 'logs'}。")
    return 0


def cmd_install(args) -> int:
    game_dir = Path(args.game_dir).expanduser()
    game_dir.mkdir(parents=True, exist_ok=True)
    try:
        vid = install.install_loader(game_dir, args.loader, args.mc)
    except install.InstallError as exc:
        print(f"安装失败: {exc}")
        return 1
    print(f"完成，版本 ID = {vid}")
    return 0


def cmd_launch(args) -> int:
    game_dir = Path(args.game_dir).expanduser()
    try:
        argv, rv, missing = launch.build(
            game_dir, args.version_id, username=args.username,
            java=args.java, max_memory=args.memory,
            extra_jvm=args.jvm_arg,
            extra_game=args.game_arg,
        )
    except launch.LaunchError as exc:
        print(f"无法构造启动命令: {exc}")
        return 1

    print(f"版本 {rv.id}  主类 {rv.main_class}")
    cp_count = 0
    if "-cp" in argv:
        cp_count = len(argv[argv.index("-cp") + 1].split(os.pathsep))
    print(f"版本声明 {len(rv.libraries)} 个库，classpath 实际 {cp_count} 条")
    if missing:
        print(f"缺少 {len(missing)} 个文件（前三个）:")
        for p in missing[:3]:
            print(f"  {p}")

    if args.dry_run:
        print("\n" + " ".join(argv))
        return 0
    try:
        proc = launch.run(argv, game_dir)
    except OSError as exc:
        print(f"启动失败: {exc}")
        return 1
    print(f"已启动，PID {proc.pid}")
    return 0


def cmd_split(args) -> int:
    mods_dir = Path(args.mods).expanduser()
    res = scan.scan(mods_dir)
    real = [f for f in res.files if f.loader in REAL_LOADERS]
    if not real:
        print("没有可拆分的模组")
        return 1

    buckets: dict[str, list[meta.ModFile]] = {}
    for f in real:
        buckets.setdefault(_loader_family(f.loader), []).append(f)

    if len(buckets) == 1:
        print("目录里只有一个加载器体系，不需要拆分")
        return 0

    moves = []
    for family, files in buckets.items():
        target = mods_dir.parent / f"mods-{family}"
        for f in files:
            moves.append((f.path, target / f.path.name))

    for src, dst in moves:
        print(f"  {src.name}  ->  {dst.parent.name}/")
    if args.dry_run:
        print(f"\n预演：共 {len(moves)} 个文件。加 --yes 真正移动。")
        return 0

    for src, dst in moves:
        dst.parent.mkdir(parents=True, exist_ok=True)
        if dst.exists():
            print(f"  跳过（目标已存在）: {dst}")
            continue
        shutil.move(str(src), str(dst))
    print(f"完成，移动了 {len(moves)} 个文件")
    return 0


def cmd_list(args) -> int:
    game_dir = Path(args.game_dir).expanduser()
    vdir = game_dir / "versions"
    if not vdir.exists():
        print(f"{vdir} 不存在")
        return 0

    rows = []
    for d in sorted(vdir.iterdir()):
        desc = d / f"{d.name}.json"
        if not desc.exists():
            continue
        try:
            data = json.loads(desc.read_text(encoding="utf-8-sig"))
        except json.JSONDecodeError:
            continue
        kind = _profile_kind(data)
        mc = data.get("inheritsFrom") or data.get("id", "")
        rows.append((d.name, kind, mc))

    if not rows:
        print("没有已安装的版本")
        return 0
    width = max(len(r[0]) for r in rows)
    print(f"{'版本 ID':<{width}}  {'加载器':<12} MC")
    for vid, kind, mc in rows:
        print(f"{vid:<{width}}  {kind:<12} {mc}")
    return 0


def _profile_kind(data: dict) -> str:
    mc = data.get("mainClass") or ""
    libs = " ".join(str(l.get("name", "")) for l in (data.get("libraries") or []))
    if "fabric" in mc.lower() or "fabric-loader" in libs:
        return "Fabric"
    if "quilt" in mc.lower() or "quilt-loader" in libs:
        return "Quilt"
    if "bootstraplauncher" in mc.lower():
        return "NeoForge" if "neoforge" in libs.lower() else "Forge"
    if "fml" in mc.lower():
        return "Forge(旧)"
    return "Vanilla"


# ---------------------------------------------------------------------- CLI

def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--game-dir", default=str(default_game_dir()),
                        help="Minecraft 根目录（默认 .minecraft）")

    p = argparse.ArgumentParser(
        prog="crossloader",
        description="统一入口，加载 Forge / Fabric / NeoForge 模组",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog=(
            "示例:\n"
            "  crossloader scan  \"D:/mc/mods\"\n"
            "  crossloader auto  \"D:/mc/mods\" --game-dir \"D:/mc\"\n"
            "  crossloader auto  \"D:/mc/mods\" --game-dir \"D:/mc\" --yes\n"
            "  crossloader install fabric 1.20.1\n"
            "  crossloader launch fabric-loader-0.16.9-1.20.1 --username Steve --dry-run\n"
            "  crossloader split \"D:/mc/mods\" --yes\n"
        ),
    )
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("scan", help="扫描 mods 目录并给出结论", parents=[common])
    s.add_argument("mods", help="mods 目录")
    s.add_argument("--loader", choices=REAL_LOADERS, help="强制指定加载器")
    s.add_argument("--mc", help="强制指定 Minecraft 版本")
    s.add_argument("--json", action="store_true", help="额外输出 JSON")
    s.set_defaults(func=cmd_scan)

    a = sub.add_parser("auto", help="自动选加载器、安装并启动", parents=[common])
    a.add_argument("mods", help="mods 目录")
    a.add_argument("--loader", choices=REAL_LOADERS, help="强制指定加载器")
    a.add_argument("--mc", help="强制指定 Minecraft 版本")
    a.add_argument("--username", default="Player", help="离线用户名")
    a.add_argument("--java", help="java 可执行文件路径")
    a.add_argument("--memory", default=None,
                   help="最大堆内存，如 4G（默认用版本 json 的推荐值）")
    a.add_argument("--yes", action="store_true", help="真正执行（默认只预演）")
    a.add_argument("--dry-run", action="store_true", help="执行到启动命令为止，不启动")
    a.set_defaults(func=cmd_auto)

    i = sub.add_parser("install", help="安装加载器", parents=[common])
    i.add_argument("loader", choices=("fabric", "quilt", "forge", "neoforge"))
    i.add_argument("mc", help="Minecraft 版本，如 1.20.1")
    i.set_defaults(func=cmd_install)

    l = sub.add_parser("launch", help="启动已安装的实例", parents=[common])
    l.add_argument("version_id", help="versions 下的版本 ID")
    l.add_argument("--username", default="Player")
    l.add_argument("--java")
    l.add_argument("--memory", default=None, help="最大堆内存，如 4G（默认用版本 json 的推荐值）")
    l.add_argument("--dry-run", action="store_true")
    l.add_argument("--jvm-arg", action="append", dest="jvm_arg", metavar="ARG",
                   help="额外 JVM 参数，可重复；如 -javaagent:xxx.jar")
    l.add_argument("--game-arg", action="append", dest="game_arg", metavar="ARG",
                   help="额外游戏参数，可重复；如 --quickPlaySingleplayer 存档名")
    l.set_defaults(func=cmd_launch)

    sp = sub.add_parser("split", help="按加载器把模组拆到不同目录", parents=[common])
    sp.add_argument("mods")
    sp.add_argument("--yes", action="store_true", help="真正移动文件")
    sp.set_defaults(func=cmd_split, dry_run=True)

    ls = sub.add_parser("list", help="列出已安装的实例", parents=[common])
    ls.set_defaults(func=cmd_list)

    return p


def main(argv=None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if args.cmd == "split":
        # split 只有显式 --yes 才动文件
        args.dry_run = not args.yes
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
