"""
mcx.install —— 用各家官方方式把加载器装进一个 .minecraft 目录

这里刻意不做"手搓 installer"，而是复用各加载器自己发布的产物：

  * Fabric / Quilt  -> meta API 直接返回一份 profile json，写盘即可
  * Forge / NeoForge -> 下载官方 installer jar，用 --installClient 跑一遍

好处是版本描述、库清单、主类、启动参数全部由官方生成，不会因为我们
猜错格式而启动失败。
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

from .launch import (
    ResolvedVersion, artifact_path, artifact_url, find_java, is_native, library_allowed,
    native_classifier, os_name,
)

META_FABRIC = "https://meta.fabricmc.net/v2"
META_QUILT = "https://meta.quiltmc.org/v3"
FORGE_MAVEN = "https://maven.minecraftforge.net"
FORGE_PROMOS = "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json"
NEOFORGE_MAVEN = "https://maven.neoforged.net/releases"
VERSION_MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"

UA = "CrossLoader/1.0 (+https://localhost)"


class InstallError(RuntimeError):
    pass


# ----------------------------------------------------------------- 网络小工具

def _open(url: str, timeout: int = 60):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    return urllib.request.urlopen(req, timeout=timeout)


def http_bytes(url: str, timeout: int = 60) -> bytes:
    try:
        with _open(url, timeout) as resp:
            return resp.read()
    except urllib.error.HTTPError as exc:
        raise InstallError(f"下载失败 {url} -> HTTP {exc.code}") from exc
    except urllib.error.URLError as exc:
        raise InstallError(f"网络不可达 {url} -> {exc.reason}") from exc


def http_json(url: str, timeout: int = 60):
    return json.loads(http_bytes(url, timeout).decode("utf-8-sig"))


def download(url: str, dest: Path, expected_sha1: str | None = None, quiet: bool = False) -> Path:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    sha1 = hashlib.sha1()
    try:
        with _open(url) as resp, open(tmp, "wb") as fh:
            total = int(resp.headers.get("Content-Length") or 0)
            done = 0
            while chunk := resp.read(1 << 16):
                fh.write(chunk)
                sha1.update(chunk)
                done += len(chunk)
                if not quiet and total and sys.stdout.isatty():
                    pct = done * 100 // total
                    sys.stdout.write(f"\r  {dest.name} {pct:3d}%  {done>>20}/{total>>20} MB")
                    sys.stdout.flush()
        if not quiet and sys.stdout.isatty():
            sys.stdout.write("\r" + " " * 72 + "\r")
    except urllib.error.HTTPError as exc:
        tmp.unlink(missing_ok=True)
        raise InstallError(f"下载失败 {url} -> HTTP {exc.code}") from exc
    except urllib.error.URLError as exc:
        tmp.unlink(missing_ok=True)
        raise InstallError(f"网络不可达 {url} -> {exc.reason}") from exc

    if expected_sha1 and sha1.hexdigest() != expected_sha1:
        tmp.unlink(missing_ok=True)
        raise InstallError(f"校验失败 {dest.name}: 期望 {expected_sha1}, 实际 {sha1.hexdigest()}")
    tmp.replace(dest)
    return dest


# --------------------------------------------------------------------- 原版

def fetch_manifest() -> dict:
    return http_json(VERSION_MANIFEST)


def install_vanilla(game_dir: Path, mc_version: str, *, quiet: bool = False,
                    with_libraries: bool = True) -> dict:
    """确保 versions/<mc>/<mc>.json 与客户端主 jar 就位。"""
    manifest = fetch_manifest()
    entry = next((v for v in manifest["versions"] if v["id"] == mc_version), None)
    if entry is None:
        raise InstallError(f"Mojang 版本清单里没有 {mc_version}")

    desc_path = game_dir / "versions" / mc_version / f"{mc_version}.json"
    if not desc_path.exists():
        data = http_bytes(entry["url"])
        desc_path.parent.mkdir(parents=True, exist_ok=True)
        desc_path.write_bytes(data)
        if not quiet:
            print(f"  写入版本描述 {desc_path.relative_to(game_dir)}")
    desc = json.loads(desc_path.read_text(encoding="utf-8-sig"))

    client = (desc.get("downloads") or {}).get("client") or {}
    if client.get("url"):
        jar = game_dir / "versions" / mc_version / f"{mc_version}.jar"
        if not jar.exists():
            download(client["url"], jar, client.get("sha1"), quiet)

    if with_libraries:
        from .launch import ResolvedVersion as RV
        rv = RV(id=mc_version)
        rv.libraries = desc.get("libraries") or []
        fetch_libraries(game_dir, rv, quiet=quiet)

    return desc


# --------------------------------------------------------------- 库与资源文件

def fetch_libraries(game_dir: Path, rv: ResolvedVersion, *, quiet: bool = False) -> int:
    """补齐 rv 里所有缺失的库（含当前平台适用的 natives）。返回下载数量。"""
    count = 0
    for lib in rv.libraries:
        if not library_allowed(lib):
            continue
        classifier = native_classifier(lib)
        if is_native(lib) and classifier is None:
            continue  # 别的平台的 natives，下载了也用不上
        rel = artifact_path(lib, classifier)
        dest = game_dir / "libraries" / rel
        if dest.exists():
            continue
        try:
            download(artifact_url(lib, classifier), dest, quiet=quiet)
            count += 1
        except InstallError as exc:
            print(f"  [跳过] {exc}", file=sys.stderr)
    return count


def fetch_assets(game_dir: Path, asset_index_id: str, *, quiet: bool = False,
                 max_files: int | None = None) -> int:
    """下载资源对象。体积大（通常数百 MB），默认不在自动流程里调用。"""
    index_path = game_dir / "assets" / "indexes" / f"{asset_index_id}.json"
    if index_path.exists():
        index = json.loads(index_path.read_text(encoding="utf-8-sig"))
    else:
        manifest = fetch_manifest()
        # 资源索引挂在版本 json 上，从最常见的几个版本描述里找
        for vid in (asset_index_id,):
            p = game_dir / "versions" / vid / f"{vid}.json"
            if p.exists():
                break
        raise InstallError(
            "缺少 assets 索引，请先安装对应原版版本（install-vanilla）再下载资源"
        )

    objects = (index.get("objects") or {})
    count = 0
    for name, obj in objects.items():
        h = obj["hash"]
        dest = game_dir / "assets" / "objects" / h[:2] / h
        if dest.exists():
            continue
        url = f"https://resources.download.minecraft.net/{h[:2]}/{h}"
        download(url, dest, h, quiet)
        count += 1
        if max_files and count >= max_files:
            break
    return count


# ------------------------------------------------------------- Fabric / Quilt

def fabric_loader_versions() -> list[str]:
    data = http_json(f"{META_FABRIC}/versions/loader")
    stable = [d["version"] for d in data if d.get("stable")]
    return stable or [d["version"] for d in data]


def quilt_loader_versions() -> list[str]:
    data = http_json(f"{META_QUILT}/versions/loader")
    return [d["version"] for d in data]


def install_fabric(game_dir: Path, mc_version: str, loader: str | None = None,
                   *, quiet: bool = False, with_libraries: bool = True) -> str:
    loader = loader or fabric_loader_versions()[0]
    profile = http_json(f"{META_FABRIC}/versions/loader/{mc_version}/{loader}/profile/json")
    version_id = profile.get("id") or f"fabric-loader-{loader}-{mc_version}"

    dest = game_dir / "versions" / version_id / f"{version_id}.json"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(profile, indent=2, ensure_ascii=False), encoding="utf-8")
    if not quiet:
        print(f"  已生成 Fabric profile: {version_id}")

    if with_libraries:
        rv = ResolvedVersion(id=version_id)
        rv.libraries = profile.get("libraries") or []
        fetch_libraries(game_dir, rv, quiet=quiet)
    return version_id


def install_quilt(game_dir: Path, mc_version: str, loader: str | None = None,
                  *, quiet: bool = False, with_libraries: bool = True) -> str:
    loader = loader or quilt_loader_versions()[0]
    profile = http_json(f"{META_QUILT}/versions/loader/{mc_version}/{loader}/profile/json")
    version_id = profile.get("id") or f"quilt-loader-{loader}-{mc_version}"
    dest = game_dir / "versions" / version_id / f"{version_id}.json"
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_text(json.dumps(profile, indent=2, ensure_ascii=False), encoding="utf-8")
    if not quiet:
        print(f"  已生成 Quilt profile: {version_id}")
    if with_libraries:
        rv = ResolvedVersion(id=version_id)
        rv.libraries = profile.get("libraries") or []
        fetch_libraries(game_dir, rv, quiet=quiet)
    return version_id


# ---------------------------------------------------------------- Forge 家族

def forge_promotions() -> dict:
    return http_json(FORGE_PROMOS).get("promos", {})


def forge_version_for(mc_version: str, channel: str = "recommended") -> str | None:
    promos = forge_promotions()
    return promos.get(f"{mc_version}-{channel}") or promos.get(f"{mc_version}-latest")


def install_forge(game_dir: Path, mc_version: str, forge_version: str | None = None,
                  *, quiet: bool = False, java: str | None = None) -> str:
    ver = forge_version or forge_version_for(mc_version)
    if not ver:
        raise InstallError(f"Forge 没有为 {mc_version} 发布版本")
    full = f"{mc_version}-{ver}"
    url = f"{FORGE_MAVEN}/net/minecraftforge/forge/{full}/forge-{full}-installer.jar"
    installer = game_dir / "installers" / f"forge-{full}-installer.jar"
    download(url, installer, quiet=quiet)

    exe = java or find_java(8)
    cmd = [exe, "-jar", str(installer), "--installClient", str(game_dir)]
    if not quiet:
        print(f"  运行 Forge installer: {' '.join(cmd[1:])}")
    proc = subprocess.run(cmd, cwd=str(game_dir), capture_output=True, text=True)
    if proc.returncode != 0:
        tail = (proc.stdout or "")[-400:] + (proc.stderr or "")[-400:]
        raise InstallError(f"Forge installer 退出码 {proc.returncode}\n{tail}")
    return f"{mc_version}-forge-{ver}" if (game_dir / "versions" / f"{mc_version}-forge-{ver}").exists() \
        else f"forge-{full}"


def neoforge_versions() -> list[str]:
    xml = http_bytes(f"{NEOFORGE_MAVEN}/net/neoforged/neoforge/maven-metadata.xml").decode()
    root = ET.fromstring(xml)
    return [v.text for v in root.iter("version") if v.text]


def neoforge_prefix(mc_version: str) -> str:
    """NeoForge 版本号 = <mc 次版本>.<mc 补丁号>.<build>。

    1.21.1 -> 21.1.x   1.20.4 -> 20.4.x   1.21 -> 21.0.x
    1.20.1 是特例，沿用了 Forge 的 47.1.x 编号。
    """
    parts = mc_version.split(".")
    if len(parts) < 2 or not parts[1].isdigit():
        raise InstallError(f"无法解析 Minecraft 版本: {mc_version}")
    major = int(parts[1])
    minor = int(parts[2]) if len(parts) > 2 and parts[2].isdigit() else 0
    if mc_version == "1.20.1":
        return "47.1."
    return f"{major}.{minor}."


def neoforge_version_for(mc_version: str) -> str | None:
    prefix = neoforge_prefix(mc_version)
    matches = [v for v in neoforge_versions() if v.startswith(prefix) and "beta" not in v.lower()]
    if not matches:
        return None

    def sort_key(v: str):
        return [int(x) if x.isdigit() else 0 for x in re.split(r"[.\-]", v)]

    return sorted(matches, key=sort_key)[-1]


def install_neoforge(game_dir: Path, mc_version: str, neo_version: str | None = None,
                     *, quiet: bool = False, java: str | None = None) -> str:
    ver = neo_version or neoforge_version_for(mc_version)
    if not ver:
        raise InstallError(f"NeoForge 没有为 {mc_version} 发布版本")
    url = f"{NEOFORGE_MAVEN}/net/neoforged/neoforge/{ver}/neoforge-{ver}-installer.jar"
    installer = game_dir / "installers" / f"neoforge-{ver}-installer.jar"
    download(url, installer, quiet=quiet)

    exe = java or find_java(21)
    cmd = [exe, "-jar", str(installer), "--installClient", str(game_dir)]
    if not quiet:
        print(f"  运行 NeoForge installer: {' '.join(cmd[1:])}")
    proc = subprocess.run(cmd, cwd=str(game_dir), capture_output=True, text=True)
    if proc.returncode != 0:
        tail = (proc.stdout or "")[-400:] + (proc.stderr or "")[-400:]
        raise InstallError(f"NeoForge installer 退出码 {proc.returncode}\n{tail}")
    return f"neoforge-{ver}"


# ------------------------------------------------------------------ 统一入口

def install_loader(game_dir: Path, loader: str, mc_version: str, *, quiet: bool = False) -> str:
    """按加载器名分派，返回可传给 launch 的 version id。"""
    game_dir = game_dir.expanduser().resolve()
    install_vanilla(game_dir, mc_version, quiet=quiet)

    if loader == "fabric":
        return install_fabric(game_dir, mc_version, quiet=quiet)
    if loader == "quilt":
        return install_quilt(game_dir, mc_version, quiet=quiet)
    if loader == "forge":
        return install_forge(game_dir, mc_version, quiet=quiet)
    if loader == "neoforge":
        return install_neoforge(game_dir, mc_version, quiet=quiet)
    raise InstallError(f"不支持的加载器: {loader}")


__all__ = [
    "InstallError", "install_vanilla", "install_fabric", "install_quilt",
    "install_forge", "install_neoforge", "install_loader", "fetch_libraries",
    "fetch_assets", "forge_version_for", "neoforge_version_for", "neoforge_prefix",
    "fabric_loader_versions", "quilt_loader_versions", "neoforge_versions",
]
