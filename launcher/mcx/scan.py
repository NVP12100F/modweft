"""
mcx.scan —— 把一堆 jar 变成可执行的结论

输出四类信息：
  1. 归属分组：哪些是 Fabric、哪些是 Forge、哪些是 NeoForge
  2. 混装检测：同一个 mods 目录里出现两种加载器的模组时，明确报冲突
  3. Minecraft 版本推荐：求所有模组版本约束的交集
  4. 完整性检查：重复 modid、缺失的强制依赖、客户端/服务端错位
"""

from __future__ import annotations

from collections import Counter, defaultdict
from dataclasses import dataclass, field
from functools import cmp_to_key
from pathlib import Path

from . import mavenver
from .meta import ModFile

# 这些 modid 是加载器基础设施，不该被当成"缺失依赖"报出来
LOADER_PROVIDED = {
    "minecraft", "forge", "neoforge", "javafml", "fabricloader", "fabric",
    "quilt_loader", "java", "lowcodefml", "mclanguage",
}

LOADER_LABEL = {
    "fabric": "Fabric",
    "quilt": "Quilt",
    "forge": "Forge",
    "neoforge": "NeoForge",
    "legacyforge": "Forge (旧版)",
    "resourcepack": "资源包",
    "shaderpack": "光影包",
    "unknown": "无法识别",
}

# 各加载器能跑的 MC 版本大区间，用于给推荐版本兜底
LOADER_ERA = {
    "fabric": ("1.14", None),
    "quilt": ("1.18.2", None),
    "forge": ("1.1", None),
    "neoforge": ("1.20.1", None),
    "legacyforge": ("1.1", "1.12.2"),
}


@dataclass
class Issue:
    level: str      # error / warn / info
    code: str
    message: str
    files: list[str] = field(default_factory=list)


@dataclass
class ScanResult:
    root: Path
    files: list[ModFile] = field(default_factory=list)
    groups: dict[str, list[ModFile]] = field(default_factory=lambda: defaultdict(list))
    issues: list[Issue] = field(default_factory=list)
    mc_suggestions: list[str] = field(default_factory=list)
    duplicate_modids: dict[str, list[str]] = field(default_factory=lambda: defaultdict(list))

    @property
    def mod_count(self) -> int:
        return sum(1 for f in self.files if f.loader in ("fabric", "quilt", "forge", "neoforge", "legacyforge"))

    @property
    def active_loaders(self) -> list[str]:
        return [k for k in self.groups if k in ("fabric", "quilt", "forge", "neoforge", "legacyforge")]


def _mc_candidates(files: list[ModFile]) -> list[str]:
    """收集所有模组写出来的 MC 版本号，作为交集求解的候选集。"""
    cands: list[str] = []
    for f in files:
        for mod in f.mods:
            if not mod.mc_spec:
                continue
            for c in mavenver.candidates([mod.mc_spec], mod.mc_scheme):
                if c not in cands:
                    cands.append(c)
    return sorted(cands, key=cmp_to_key(mavenver.compare))


def _common_versions(files: list[ModFile], cands: list[str]) -> list[str]:
    """保留那些能满足所有模组 MC 约束的候选版本。"""
    ok: list[str] = []
    for v in cands:
        if all(
            mavenver.satisfies(v, mod.mc_spec, mod.mc_scheme)
            for f in files
            for mod in f.mods
            if mod.mc_spec
        ):
            ok.append(v)
    return ok


def scan(folder: Path) -> ScanResult:
    from .meta import inspect_dir

    res = ScanResult(root=folder)
    res.files = inspect_dir(folder)

    for f in res.files:
        res.groups[f.loader].append(f)

    # --- 无法识别的文件
    for f in res.files:
        if f.loader == "unknown":
            res.issues.append(Issue(
                "warn", "unknown-file",
                f"{f.path.name} 不是可识别的模组（可能是库、补丁或损坏文件）",
                [f.path.name],
            ))
        elif f.error:
            res.issues.append(Issue("warn", "parse-soft", f"{f.path.name}: {f.error}", [f.path.name]))

    # --- 跨加载器混装：这是这个工具存在的理由，必须说清楚
    real = [f for f in res.files if f.loader in ("fabric", "quilt", "forge", "neoforge", "legacyforge")]
    kinds = {f.loader for f in real}
    # quilt 和 fabric 算同一族
    if "quilt" in kinds and "fabric" in kinds:
        kinds.discard("quilt")
    if len(kinds) > 1:
        detail = "，".join(
            f"{LOADER_LABEL[k]} {len([f for f in real if f.loader == k])} 个"
            for k in sorted(kinds)
        )
        res.issues.append(Issue(
            "error", "mixed-loaders",
            f"同一目录混装了多个加载器体系的模组（{detail}）。"
            "这些模组无法在同一个进程中一起加载，需要拆成独立实例。",
            [f.path.name for f in real],
        ))

    # --- 重复 modid
    for f in real:
        if f.primary and f.primary.modid:
            res.duplicate_modids[f.primary.modid].append(f.path.name)
    for modid, files in res.duplicate_modids.items():
        if len(files) > 1:
            res.issues.append(Issue(
                "error", "duplicate-modid",
                f"模组 ID “{modid}” 出现 {len(files)} 次，游戏只会加载其中一个，必然冲突或丢功能。",
                files,
            ))

    # --- 缺失的强制依赖
    provided = {m.modid for f in real for m in f.mods if m.modid}
    for f in real:
        for mod in f.mods:
            for dep in mod.dependencies:
                if not dep.mandatory or dep.modid in LOADER_PROVIDED:
                    continue
                if dep.modid in provided:
                    # 版本是否满足
                    hits = [m for g in real for m in g.mods if m.modid == dep.modid]
                    if dep.spec and hits and not any(
                        mavenver.satisfies(m.version, dep.spec, dep.scheme) for m in hits
                    ):
                        res.issues.append(Issue(
                            "warn", "dep-version",
                            f"{f.name} 要求 {dep.modid} {dep.spec}，但当前是 "
                            f"{'/'.join(m.version for m in hits)}",
                            [f.path.name],
                        ))
                else:
                    res.issues.append(Issue(
                        "warn", "missing-dep",
                        f"{f.name} 缺少前置模组 {dep.modid}"
                        + (f" ({dep.spec})" if dep.spec else ""),
                        [f.path.name],
                    ))

    # --- MC 版本交集
    cands = _mc_candidates(real)
    common = _common_versions(real, cands)
    if common:
        # 取交集里"最靠后"的：通常作者会兼容到自己声明区间的上限
        res.mc_suggestions = common
    elif real:
        res.issues.append(Issue(
            "error", "no-common-mc",
            "这批模组的 Minecraft 版本要求没有交集，无法组成一个可启动的实例。",
            [f.path.name for f in real],
        ))

    # --- 纯服务端模组混进客户端目录的提示
    for f in real:
        p = f.primary
        if p and p.side == "SERVER":
            res.issues.append(Issue(
                "info", "server-only",
                f"{f.name} 是服务端专用模组，装在客户端目录不会生效",
                [f.path.name],
            ))

    return res


def render(res: ScanResult) -> str:
    """给人看的报告。"""
    lines: list[str] = []
    c = res.mod_count

    lines.append(f"目录: {res.root}")
    lines.append(f"扫到 {len(res.files)} 个文件，其中 {c} 个是模组")
    lines.append("")

    if c:
        lines.append("加载器分布:")
        for k in ("fabric", "quilt", "forge", "neoforge", "legacyforge", "resourcepack", "shaderpack", "unknown"):
            fl = res.groups.get(k)
            if not fl:
                continue
            lines.append(f"  {LOADER_LABEL[k]:<12} {len(fl):>3} 个")
        lines.append("")

    if res.mc_suggestions:
        if len(res.mc_suggestions) == 1:
            lines.append(f"可用 Minecraft 版本: {res.mc_suggestions[0]}")
        else:
            lines.append(
                "可用 Minecraft 版本: " + " / ".join(res.mc_suggestions)
                + "  （推荐 " + res.mc_suggestions[-1] + "）"
            )
        lines.append("")

    if res.active_loaders:
        lines.append("模组清单:")
        for k in ("fabric", "quilt", "forge", "neoforge", "legacyforge"):
            for f in res.groups.get(k, []):
                p = f.primary
                ver = f" {p.version}" if p and p.version else ""
                mc = ""
                if p and p.mc_spec:
                    mc = f"  [MC {p.mc_spec}]"
                lines.append(f"  [{LOADER_LABEL[k]}] {f.name}{ver}{mc}")
        lines.append("")

    if res.issues:
        order = {"error": 0, "warn": 1, "info": 2}
        lines.append("检查结果:")
        for issue in sorted(res.issues, key=lambda i: order.get(i.level, 3)):
            tag = {"error": "错误", "warn": "警告", "info": "提示"}[issue.level]
            lines.append(f"  [{tag}] {issue.message}")
        lines.append("")

    return "\n".join(lines)


__all__ = ["Issue", "ScanResult", "scan", "render", "LOADER_LABEL", "LOADER_PROVIDED"]
