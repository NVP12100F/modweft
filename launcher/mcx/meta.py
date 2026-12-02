"""
mcx.meta —— 从 jar 里读出"这个模组是谁家的"

判定顺序（按 jar 内文件的存在性 + 内容特征）：

    1. fabric.mod.json                  -> Fabric（含 quilt_loader 则标 Quilt）
    2. META-INF/neoforge.mods.toml      -> NeoForge
    3. META-INF/mods.toml               -> Forge 或 NeoForge，看依赖里写的是
                                           modId="forge" 还是 "neoforge"
    4. META-INF/mcmod.info              -> 旧版 Forge (1.7.10 ~ 1.12.2)
    5. pack.mcmeta / shaders/           -> 资源包 / 光影，不是模组

第 3 步的区分是整个模块里唯一真正棘手的地方：Forge 和 NeoForge 的
mods.toml 是同一套格式（modLoader 都叫 "javafml"），只能靠依赖声明里的
modId 分辨——Forge 的模组依赖 "forge"，NeoForge 的依赖 "neoforge"。
"""

from __future__ import annotations

import json
import re
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

try:
    import tomllib  # Python 3.11+
except ModuleNotFoundError:  # pragma: no cover
    tomllib = None  # type: ignore[assignment]

LOADERS = ("fabric", "quilt", "forge", "neoforge", "legacyforge", "resourcepack", "shaderpack", "unknown")


@dataclass
class Dependency:
    modid: str
    spec: str | None = None       # 版本范围，原样保留
    mandatory: bool = True
    side: str = "BOTH"            # BOTH / CLIENT / SERVER
    scheme: str = "maven"         # 该 spec 属于哪套语法


@dataclass
class ModEntry:
    """jar 里描述的一个模组（一个 jar 可以塞多个）。"""
    modid: str
    version: str = ""
    name: str = ""
    description: str = ""
    side: str = "BOTH"            # 环境：BOTH / CLIENT / SERVER
    loader: str = "unknown"
    mc_spec: str | None = None    # 对 minecraft 的版本约束
    mc_scheme: str = "maven"
    loader_spec: str | None = None
    dependencies: list[Dependency] = field(default_factory=list)
    mixins: list[str] = field(default_factory=list)
    entrypoints: dict[str, list[str]] = field(default_factory=dict)


@dataclass
class ModFile:
    path: Path
    loader: str = "unknown"
    mods: list[ModEntry] = field(default_factory=list)
    sha1: str = ""
    size: int = 0
    error: str = ""
    nested_jars: list[str] = field(default_factory=list)  # JiJ (Jar-in-Jar)

    @property
    def primary(self) -> ModEntry | None:
        return self.mods[0] if self.mods else None

    @property
    def name(self) -> str:
        p = self.primary
        return p.name if p and p.name else self.path.stem

    @property
    def modid(self) -> str:
        p = self.primary
        return p.modid if p else ""


def _read_text(zf: zipfile.ZipFile, name: str) -> str:
    raw = zf.read(name)
    # mod 作者用的编码五花八门，容错优先
    for enc in ("utf-8-sig", "utf-8", "latin-1"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("utf-8", "replace")


def _load_json(text: str) -> dict | list | None:
    text = text.strip()
    if not text:
        return None
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        # 有些老 jar 的 json 带尾逗号 / 单引号，退一步做宽松修复
        fixed = re.sub(r",\s*([}\]])", r"\1", text)
        try:
            return json.loads(fixed)
        except json.JSONDecodeError:
            return None


def _as_list(value) -> list:
    if value is None:
        return []
    if isinstance(value, list):
        return value
    return [value]


# --------------------------------------------------------------- fabric.mod.json

def _parse_fabric(data: dict) -> ModFile:
    """注意：depends 里的 minecraft / fabricloader 用的是 Fabric 谓词语法。"""
    mod = ModEntry(
        modid=str(data.get("id", "")),
        version=str(data.get("version", "")),
        name=str(data.get("name", "")),
        description=str(data.get("description", "")),
        side=str(data.get("environment", "BOTH")).upper().replace("*", "BOTH"),
        loader="fabric",
    )
    mod.mixins = [str(m) for m in _as_list(data.get("mixins")) if isinstance(m, str)]
    eps = data.get("entrypoints") or {}
    if isinstance(eps, dict):
        mod.entrypoints = {k: [str(x) for x in _as_list(v) if isinstance(x, str)] for k, v in eps.items()}

    depends = data.get("depends") or {}
    if isinstance(depends, dict):
        for dep_id, spec in depends.items():
            specs = _as_list(spec)
            # 数组形式的 depends 表示"满足任意一个即可"，这里拼成 OR
            joined = " || ".join(str(s) for s in specs) if specs else None
            if dep_id == "minecraft":
                mod.mc_spec = joined
                mod.mc_scheme = "fabric"
            elif dep_id == "fabricloader":
                mod.loader_spec = joined
            elif dep_id == "java":
                continue
            else:
                mod.dependencies.append(
                    Dependency(modid=dep_id, spec=joined, scheme="fabric")
                )

    # 有一个 modid 叫 quilt_loader / org.quiltmc 就说明是 Quilt 模组
    flags = data.get("quilt_loader") is not None or any(
        d.modid in ("quilt_loader", "quilted_fabric_api", "org.quiltmc.quilted-fabric-api")
        for d in mod.dependencies
    )
    if flags:
        mod.loader = "quilt"

    mf = ModFile(path=Path("."), loader=mod.loader, mods=[mod])
    return mf


# ---------------------------------------------------------------- mods.toml

_MC_TOML_TOML = "META-INF/mods.toml"
_MC_TOML_NEO = "META-INF/neoforge.mods.toml"


def _load_toml(text: str) -> dict | None:
    if tomllib is None:
        return None
    try:
        return tomllib.loads(text)
    except Exception:
        return None


def _toml_fallback(text: str) -> dict:
    """tomllib 解析失败时的兜底：正则捞关键字段。

    相当多的老 Forge 模组 mods.toml 里存在未转义的反斜杠或重复键，
    会让标准 TOML 解析器直接报错，但 mod 在游戏里是能加载的。
    """
    result: dict = {"mods": [], "dependencies": {}}

    # 按 [[mods]] 切段
    blocks = re.split(r"^\s*\[\[mods\]\]\s*$", text, flags=re.M)
    for block in blocks[1:]:
        entry: dict = {}
        for key in ("modId", "version", "displayName", "description"):
            m = re.search(rf'^\s*{key}\s*=\s*"((?:[^"\\]|\\.)*)"', block, flags=re.M)
            if m:
                entry[key] = m.group(1).replace('\\"', '"')
        if entry.get("modId"):
            result["mods"].append(entry)

    # 依赖段：[[dependencies.<modid>]]
    for m in re.finditer(r"\[\[dependencies\.([^\]]+)\]\]", text):
        owner = m.group(1).strip().strip('"')
        seg = text[m.end():]
        nxt = re.search(r"^\s*\[\[", seg, flags=re.M)
        seg = seg[: nxt.start()] if nxt else seg
        dep: dict = {"owner": owner}
        for key in ("modId", "versionRange", "type", "mandatory", "side"):
            mm = re.search(rf'^\s*{key}\s*=\s*(.+?)\s*$', seg, flags=re.M)
            if mm:
                dep[key] = mm.group(1).strip().strip('"')
        if dep.get("modId"):
            result["dependencies"].setdefault(owner, []).append(dep)

    m = re.search(r'^\s*loaderVersion\s*=\s*"([^"]*)"', text, flags=re.M)
    if m:
        result["loaderVersion"] = m.group(1)
    return result


def _dependency_from_toml(dep: dict, scheme: str = "maven") -> Dependency:
    mandatory_raw = str(dep.get("mandatory", "true")).lower()
    mandatory = mandatory_raw in ("true", "1", "yes")
    # NeoForge 用 type 取代 mandatory
    dtype = str(dep.get("type", "")).lower()
    if dtype:
        mandatory = dtype == "required"
    side = str(dep.get("side", "BOTH")).upper()
    return Dependency(
        modid=str(dep.get("modId", "")),
        spec=dep.get("versionRange"),
        mandatory=mandatory,
        side=side,
        scheme=scheme,
    )


def _parse_mods_toml(data: dict, fallback_used: bool) -> ModFile:
    raw_mods = data.get("mods") or []
    if isinstance(raw_mods, dict):  # 极少数 mod 写成 [mods]
        raw_mods = [raw_mods]
    mods: list[ModEntry] = []
    deps_by_owner: dict[str, list[Dependency]] = {}

    for owner, deps in (data.get("dependencies") or {}).items():
        if isinstance(deps, dict):
            deps = [deps]
        deps_by_owner[str(owner)] = [_dependency_from_toml(d) for d in deps if isinstance(d, dict)]

    for raw in raw_mods:
        if not isinstance(raw, dict):
            continue
        mod = ModEntry(
            modid=str(raw.get("modId", "")),
            version=str(raw.get("version", "")),
            name=str(raw.get("displayName", "") or raw.get("modId", "")),
            description=str(raw.get("description", "")),
            loader="forge",
        )
        key = mod.modid
        mod.dependencies = deps_by_owner.get(key, [])

        # 从依赖表里提取 minecraft / forge / neoforge 的约束
        for dep in mod.dependencies:
            if dep.modid == "minecraft":
                mod.mc_spec = dep.spec
                mod.mc_scheme = "maven"
            elif dep.modid in ("forge", "javafml"):
                mod.loader_spec = dep.spec

        mods.append(mod)

    # 判定 Forge 还是 NeoForge：看有没有任何依赖指向 neoforge
    has_neoforge = any(
        d.modid == "neoforge" for mod in mods for d in mod.dependencies
    )
    loader = "neoforge" if has_neoforge else "forge"
    for mod in mods:
        mod.loader = loader
        # NeoForge 自己也要求依赖 neoforge，若 mod 只写了 forge，补判一次
        if loader == "forge" and mod.mc_spec:
            pass

    return ModFile(path=Path("."), loader=loader, mods=mods)


# --------------------------------------------------------------- mcmod.info

def _parse_mcmod_info(data: list | dict) -> ModFile:
    entries = data if isinstance(data, list) else [data]
    mods: list[ModEntry] = []
    for raw in entries:
        if not isinstance(raw, dict):
            continue
        mod = ModEntry(
            modid=str(raw.get("modid", "")),
            version=str(raw.get("version", "")),
            name=str(raw.get("name", "")),
            description=str(raw.get("description", "")),
            loader="legacyforge",
        )
        mcver = raw.get("mcversion")
        if mcver:
            mod.mc_spec = str(mcver)
            mod.mc_scheme = "fabric"  # 精确匹配即可，用哪套都行
        deps = raw.get("dependencies") or []
        for dep in _as_list(deps):
            if isinstance(dep, str):
                mod.dependencies.append(Dependency(modid=dep, spec=None, mandatory=False))
        mods.append(mod)
    return ModFile(path=Path("."), loader="legacyforge", mods=mods)


# ------------------------------------------------------------------- 主入口

def inspect_jar(path: Path) -> ModFile:
    """读一个 jar，返回它的加载器归属与模组清单。"""
    result = ModFile(path=path)
    try:
        result.size = path.stat().st_size
    except OSError:
        pass

    try:
        with zipfile.ZipFile(path) as zf:
            names = set(zf.namelist())

            # --- Fabric / Quilt
            if "fabric.mod.json" in names:
                data = _load_json(_read_text(zf, "fabric.mod.json"))
                if isinstance(data, dict):
                    parsed = _parse_fabric(data)
                    result.mods = parsed.mods
                    result.loader = parsed.loader
                    _collect_nested(zf, names, result)
                    return result
                result.error = "fabric.mod.json 无法解析"
                return result

            # --- NeoForge（有独立文件名，最可靠）
            if _MC_TOML_NEO in names:
                text = _read_text(zf, _MC_TOML_NEO)
                data = _load_toml(text)
                fallback = False
                if data is None:
                    data = _toml_fallback(text)
                    fallback = True
                parsed = _parse_mods_toml(data, fallback)
                result.mods = parsed.mods
                result.loader = "neoforge"
                for m in result.mods:
                    m.loader = "neoforge"
                _collect_nested(zf, names, result)
                return result

            # --- Forge / NeoForge（靠依赖里的 modId 分辨）
            if _MC_TOML_TOML in names:
                text = _read_text(zf, _MC_TOML_TOML)
                data = _load_toml(text)
                fallback = False
                if data is None:
                    data = _toml_fallback(text)
                    fallback = True
                parsed = _parse_mods_toml(data, fallback)
                result.mods = parsed.mods
                result.loader = parsed.loader
                if fallback:
                    result.error = "mods.toml 非标准语法，已用宽松模式解析"
                _collect_nested(zf, names, result)
                return result

            # --- 旧版 Forge
            if "mcmod.info" in names:
                data = _load_json(_read_text(zf, "mcmod.info"))
                if data is not None:
                    parsed = _parse_mcmod_info(data)
                    result.mods = parsed.mods
                    result.loader = "legacyforge"
                    return result
                result.error = "mcmod.info 无法解析"
                return result
            if "META-INF/MANIFEST.MF" in names and "FMLCorePlugin" in _read_text(zf, "META-INF/MANIFEST.MF"):
                result.loader = "legacyforge"
                result.mods = [ModEntry(modid=path.stem, name=path.stem, loader="legacyforge")]
                return result

            # --- 不是模组
            if "shaders" in {n.split("/")[0] for n in names}:
                result.loader = "shaderpack"
                return result
            if "pack.mcmeta" in names:
                result.loader = "resourcepack"
                return result
            if "datapack" in " ".join(n for n in names if n.endswith("pack.mcmeta")).lower():
                result.loader = "resourcepack"
                return result

            result.loader = "unknown"
            return result

    except zipfile.BadZipFile:
        result.error = "不是有效的 zip/jar"
        result.loader = "unknown"
        return result
    except (OSError, KeyError, RuntimeError) as exc:
        result.error = f"读取失败: {exc}"
        result.loader = "unknown"
        return result


def _collect_nested(zf: zipfile.ZipFile, names: set[str], result: ModFile) -> None:
    """记录 Jar-in-Jar 内嵌模组（Fabric/Forge 都可能嵌）。"""
    for n in names:
        low = n.lower()
        if low.endswith(".jar") and low.startswith(("meta-inf/jars/", "meta-inf/versions/", "jars/")):
            result.nested_jars.append(n)


def inspect_dir(folder: Path) -> list[ModFile]:
    """扫描一个目录下所有 .jar / .zip。"""
    out: list[ModFile] = []
    if not folder.exists():
        return out
    for p in sorted(folder.iterdir()):
        if p.is_file() and p.suffix.lower() in (".jar", ".zip"):
            out.append(inspect_jar(p))
    return out


__all__ = ["LOADERS", "Dependency", "ModEntry", "ModFile", "inspect_jar", "inspect_dir"]
