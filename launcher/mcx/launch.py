"""
mcx.launch —— 从 version json 到一条可执行的 java 命令

三种加载器的 installer 最终都会在 .minecraft/versions/<id>/<id>.json
留下一份"增量"版本描述（带 inheritsFrom）。Forge 和 NeoForge 靠
BootstrapLauncher 接管主类，Fabric/Quilt 靠 KnotClient 接管，所以
这里只要把描述文件忠实还原成参数，加载器自己就会接手后续的
模组发现与类转换。

需要处理的现实细节：
  * inheritsFrom 可能有多层，libraries 要按 maven 坐标合并去重
  * arguments 是"父在前、子在后"的追加关系（Fabric 的 profile 里
    game 数组是空的，若当成覆盖就会丢失 --username 等参数）
  * Forge 的 --module-path 里的分隔符在模板中是硬编码的 ':'，
    Windows 上必须换成 ';'，而且只能在替换占位符**之前**按 ':' 切分，
    否则盘符里的 ':' 会被误切
  * 1.19 之前 natives 走 classifiers，之后走独立 jar，两种都要处理
"""

from __future__ import annotations

import json
import os
import platform
import re
import subprocess
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

from . import mavenver

PLACEHOLDER = re.compile(r"\$\{([A-Za-z0-9_]+)\}")
DEFAULT_LIB_URL = "https://libraries.minecraft.net/"


class LaunchError(RuntimeError):
    pass


# ------------------------------------------------------------------ 坐标解析

def parse_coord(name: str) -> tuple[str, str, str, str | None, str]:
    """group:artifact:version[:classifier][@ext] -> 五元组。"""
    ext = "jar"
    if "@" in name:
        name, ext = name.rsplit("@", 1)
    parts = name.split(":")
    if len(parts) < 3:
        raise LaunchError(f"无法解析 maven 坐标: {name}")
    group, artifact, version = parts[0], parts[1], parts[2]
    classifier = parts[3] if len(parts) > 3 else None
    return group, artifact, version, classifier, ext


def coord_to_path(name: str) -> str:
    group, artifact, version, classifier, ext = parse_coord(name)
    base = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}"
    if classifier:
        base += f"-{classifier}"
    return f"{base}.{ext}"


def coord_key(name: str) -> str:
    """用于去重：group:artifact:classifier（不含版本）。

    必须区分 classifier。同一个 artifact 的主 jar 和 natives jar 是两条
    独立记录：忽略 classifier 会把 114 个库压成 56 个，natives 全被主 jar
    覆盖掉——这是拿真实版本 json 一跑就露馅的 bug。
    """
    group, artifact, _version, classifier, _ext = parse_coord(name)
    return f"{group}:{artifact}:{classifier or ''}"


# -------------------------------------------------------------------- 规则求值

def os_name() -> str:
    s = platform.system().lower()
    return {"windows": "windows", "darwin": "osx", "linux": "linux"}.get(s, s)


def os_arch() -> str:
    m = platform.machine().lower()
    if m in ("amd64", "x86_64"):
        return "x86_64"
    if m in ("arm64", "aarch64"):
        return "arm64"
    return m


def _rule_matches(rule: dict) -> bool:
    os_rule = rule.get("os")
    if os_rule:
        if "name" in os_rule and os_rule["name"] != os_name():
            return False
        if "arch" in os_rule and os_rule["arch"] != os_arch():
            return False
        # os.version 是正则，os.versionRange 是 {min,max} 对象——两种都要认。
        # 26.x 用 versionRange 让 ZGC 与 G1 互斥，忽略它会导致两套 GC
        # 参数同时生效，JVM 直接报 "Multiple garbage collectors selected"。
        if "version" in os_rule:
            if not re.search(os_rule["version"], platform.version()):
                return False
        version_range = os_rule.get("versionRange")
        if version_range:
            current = platform.version()
            minimum = version_range.get("min")
            maximum = version_range.get("max")
            if minimum and mavenver.compare(current, minimum) < 0:
                return False
            if maximum and mavenver.compare(current, maximum) > 0:
                return False
    feats = rule.get("features")
    if feats:
        # demo / quickPlay / 自定义分辨率这些可选特性我们一律不开，
        # 所以任何"要求开启"的规则都不匹配。
        for _k, want in feats.items():
            if want:
                return False
    return True


def library_allowed(lib: dict) -> bool:
    rules = lib.get("rules")
    if not rules:
        return True
    allowed = False
    for rule in rules:
        if _rule_matches(rule):
            allowed = rule.get("action") == "allow"
    return allowed


def artifact_path(lib: dict, classifier: str | None = None) -> str:
    downloads = lib.get("downloads") or {}
    if classifier:
        cls = downloads.get("classifiers") or {}
        if classifier in cls and cls[classifier].get("path"):
            return cls[classifier]["path"]
        name = lib["name"]
        if ":" in name and len(name.split(":")) == 3:
            name = f"{name}:{classifier}"
        return coord_to_path(name)
    art = downloads.get("artifact") or {}
    if art.get("path"):
        return art["path"]
    return coord_to_path(lib["name"])


def artifact_url(lib: dict, classifier: str | None = None) -> str:
    downloads = lib.get("downloads") or {}
    if classifier:
        cls = downloads.get("classifiers") or {}
        if classifier in cls and cls[classifier].get("url"):
            return cls[classifier]["url"]
    else:
        art = downloads.get("artifact") or {}
        if art.get("url"):
            return art["url"]
    base = lib.get("url") or DEFAULT_LIB_URL
    return base.rstrip("/") + "/" + artifact_path(lib, classifier)


def is_native(lib: dict) -> bool:
    """是否是 natives 包——不管当前平台用不用得上。"""
    if lib.get("natives"):
        return True
    _g, _a, _v, classifier, _e = parse_coord(lib.get("name", ""))
    return bool(classifier and classifier.startswith("natives-"))


def native_classifier(lib: dict) -> str | None:
    """返回该库在当前平台上的 natives classifier（没有或不适用则 None）。"""
    natives = lib.get("natives")
    if natives:
        key = os_name()
        value = natives.get(key)
        if value:
            return value.replace("${arch}", "64" if os_arch() == "x86_64" else "32")
        return None

    # 1.19+ 把 natives 直接写成带 classifier 的独立 artifact。
    # 这里要精确匹配平台和架构：natives-windows-arm64 在 x86_64 机器上不能用。
    _g, _a, _v, classifier, _e = parse_coord(lib["name"])
    if not classifier or not classifier.startswith("natives-"):
        return None

    arch = os_arch()
    if os_name() == "osx":
        expected = "natives-macos-arm64" if arch == "arm64" else "natives-macos"
    else:
        expected = f"natives-{os_name()}-arm64" if arch == "arm64" else f"natives-{os_name()}"
    return classifier if classifier == expected else None


# ------------------------------------------------------------------ 版本链合并

@dataclass
class ResolvedVersion:
    id: str
    main_class: str = "net.minecraft.client.main.Main"
    libraries: list[dict] = field(default_factory=list)
    jvm_args: list = field(default_factory=list)
    game_args: list = field(default_factory=list)
    legacy_args: str | None = None
    assets_index: str = "legacy"
    assets_dir_name: str = "legacy"
    java_major: int = 8
    version_type: str = "release"
    client_jar: Path | None = None
    jar_id: str | None = None


def load_chain(game_dir: Path, version_id: str) -> list[tuple[str, dict]]:
    chain: list[tuple[str, dict]] = []
    seen: set[str] = set()
    cur: str | None = version_id
    while cur:
        if cur in seen:
            raise LaunchError(f"版本继承成环: {cur}")
        seen.add(cur)
        desc = game_dir / "versions" / cur / f"{cur}.json"
        if not desc.exists():
            raise LaunchError(f"缺少版本描述文件: {desc}")
        try:
            data = json.loads(desc.read_text(encoding="utf-8-sig"))
        except json.JSONDecodeError as exc:
            raise LaunchError(f"{desc.name} 不是合法 JSON: {exc}") from exc
        chain.append((cur, data))
        cur = data.get("inheritsFrom")
    return chain


def merge_chain(chain: list[tuple[str, dict]], game_dir: Path) -> ResolvedVersion:
    rv = ResolvedVersion(id=chain[0][0])

    libs: dict[str, dict] = {}
    order: list[str] = []
    for _vid, data in reversed(chain):
        for lib in data.get("libraries") or []:
            if not isinstance(lib, dict) or "name" not in lib:
                continue
            key = coord_key(lib["name"])
            if key not in libs:
                order.append(key)
            libs[key] = lib  # 子版本覆盖父版本

    rv.libraries = [libs[k] for k in order]

    for _vid, data in reversed(chain):
        args = data.get("arguments")
        if isinstance(args, dict):
            # 26.x 起 Mojang 新增 default-user-jvm：一组推荐给用户的 JVM 参数
            # （-Xmx4G、ZGC、UseCompactObjectHeaders 等）。必须放在 jvm 之前，
            # 让后面用户指定的内存能覆盖它。
            rv.jvm_args.extend(args.get("default-user-jvm") or [])
            rv.jvm_args.extend(args.get("jvm") or [])
            rv.game_args.extend(args.get("game") or [])
        if data.get("minecraftArguments"):
            rv.legacy_args = data["minecraftArguments"]
        if data.get("mainClass"):
            rv.main_class = data["mainClass"]
        if data.get("assetIndex"):
            rv.assets_index = data["assetIndex"].get("id", rv.assets_index)
            rv.assets_dir_name = data["assetIndex"].get("id", rv.assets_dir_name)
        if data.get("assets"):
            rv.assets_dir_name = data["assets"]
        jv = data.get("javaVersion") or {}
        if jv.get("majorVersion"):
            rv.java_major = int(jv["majorVersion"])
        if data.get("type"):
            rv.version_type = data["type"]

    # 客户端主 jar：沿继承链找第一个真实存在的
    for vid, data in chain:
        jar_id = data.get("jar") or vid
        candidate = game_dir / "versions" / jar_id / f"{jar_id}.jar"
        if candidate.exists():
            rv.client_jar = candidate
            rv.jar_id = jar_id
            break

    return rv


# ------------------------------------------------------------------ 参数与路径

def fix_module_path(args: list, sep: str) -> list:
    """把 -p / --module-path 的值改成当前平台的分隔符。

    只在模板阶段做（此时值里全是 ${library_directory}/... 片段，
    唯一出现的 ':' 就是分隔符），避免误伤 Windows 的盘符冒号。
    """
    if sep == ":":
        return args
    out: list = []
    i = 0
    while i < len(args):
        item = args[i]
        if isinstance(item, str) and item in ("-p", "--module-path") and i + 1 < len(args):
            nxt = args[i + 1]
            if isinstance(nxt, str) and "${" in nxt and ":" in nxt:
                nxt = sep.join(nxt.split(":"))
            out.extend([item, nxt])
            i += 2
            continue
        if isinstance(item, str) and item.startswith("--module-path="):
            val = item.split("=", 1)[1]
            if "${" in val and ":" in val:
                item = "--module-path=" + sep.join(val.split(":"))
        out.append(item)
        i += 1
    return out


def substitute(text: str, table: dict[str, str], unknown: list[str]) -> str:
    def repl(m: re.Match) -> str:
        key = m.group(1)
        if key in table:
            return table[key]
        unknown.append(key)
        return m.group(0)

    return PLACEHOLDER.sub(repl, text)


def _has_xmx(args: list) -> bool:
    """判断 jvm 参数里是否已经有 -Xmx。

    注意元素可能是 {"rules":..., "value":[...]} 这种 dict 形式——
    26.3 的 default-user-jvm 就是这样写的，只看字符串会漏掉，
    于是又补一个 -Xmx2G 把推荐的 4G 覆盖掉。
    """
    for item in args:
        if isinstance(item, str) and item.startswith("-Xmx"):
            return True
        if isinstance(item, dict):
            value = item.get("value")
            values = [value] if isinstance(value, str) else (value or [])
            if any(isinstance(v, str) and v.startswith("-Xmx") for v in values):
                return True
    return False


def _flatten_args(args: list, table: dict[str, str], unknown: list[str]) -> list[str]:
    """arguments 数组里的元素可以是字符串，也可以是 {"rules":..,"value":..}。

    每个元素都当成一个完整的命令行参数，不按空格再切一次——这是原版
    启动器的行为。Fabric 的 profile 里存在 "-DFabricMcEmu=... " 这种带
    尾部空格的写法，切词会把它拆坏。
    """
    out: list[str] = []
    for item in args:
        if isinstance(item, str):
            out.append(substitute(item, table, unknown).strip())
        elif isinstance(item, dict):
            if "rules" in item:
                allowed = False
                for rule in item["rules"]:
                    if _rule_matches(rule):
                        allowed = rule.get("action") == "allow"
                if not allowed:
                    continue
            value = item.get("value")
            for v in ([value] if isinstance(value, str) else (value or [])):
                if isinstance(v, str):
                    out.append(substitute(v, table, unknown))
    return out


_EMPTY_OK_FLAGS = ("--clientId", "--xuid", "--userProperties", "--authSession")


def _drop_empty_flags(args: list[str]) -> list[str]:
    """值为空的选填参数整对丢掉。

    game 参数里有 --clientId ${clientid} / --xuid ${auth_xuid}，离线启动时
    这两个占位符替换出来是空串。传 "--clientId" 加空参数给游戏不如不传。
    """
    out: list[str] = []
    i = 0
    while i < len(args):
        if args[i] in _EMPTY_OK_FLAGS and i + 1 < len(args) and args[i + 1].strip() == "":
            i += 2
            continue
        out.append(args[i])
        i += 1
    return out


def natives_target(rv: ResolvedVersion, natives_dir: Path) -> Path:
    """新版 MC 把 native 库解压到 natives/<id>/java 这类子目录。

    26.3 的 jvm 参数里是 -Djava.library.path=${natives_directory}/java，
    1.18 及更早没有后缀。跟着官方参数的指向走，才不会出现
    "dll 解压了但 java.library.path 指在别处"的情况。
    """
    marker = "-Djava.library.path=${natives_directory}"
    for arg in rv.jvm_args:
        if isinstance(arg, str) and arg.startswith(marker):
            suffix = arg[len(marker):].strip()
            if suffix:
                return natives_dir / suffix.strip("/").replace("/", os.sep)
    return natives_dir


def ensure_natives(resolved: ResolvedVersion, game_dir: Path, natives_dir: Path, missing: list[Path]) -> None:
    natives_dir.mkdir(parents=True, exist_ok=True)
    extracted = 0
    for lib in resolved.libraries:
        if not library_allowed(lib):
            continue
        classifier = native_classifier(lib)
        if not classifier:
            continue
        jar = game_dir / "libraries" / artifact_path(lib, classifier)
        if not jar.exists():
            missing.append(jar)
            continue
        exclude = ((lib.get("extract") or {}).get("exclude")) or []
        with zipfile.ZipFile(jar) as zf:
            for member in zf.namelist():
                if member.endswith("/") or any(member.startswith(e) for e in exclude):
                    continue
                target = natives_dir / Path(member).name
                if target.exists():
                    continue
                target.write_bytes(zf.read(member))
                extracted += 1


def build(
    game_dir: Path,
    version_id: str,
    *,
    username: str = "Player",
    uuid: str | None = None,
    token: str = "0",
    java: str | None = None,
    max_memory: str | None = None,
    extra_jvm: list[str] | None = None,
    extra_game: list[str] | None = None,
) -> tuple[list[str], ResolvedVersion, list[Path]]:
    """构造完整 java 命令行。返回 (argv, 解析结果, 缺失文件清单)。"""
    game_dir = game_dir.expanduser().resolve()
    # JDK 26 的 C2 在编译 mcbridge agent 自身的方法时会触发
    # buildOopMap.cpp:304 / access violation（编译任务逐个小方法推进）。
    # 只要 agent 在 JVM 里，就默认把 mcbridge.agent.* 排除出 C2；
    # 这些不是热点方法，C1 足够，避免用户手动加参数才能稳定启动。
    if extra_jvm:
        has_agent = any("mcbridge-agent.jar" in a for a in extra_jvm)
        if has_agent and not any("CompileCommand" in a for a in extra_jvm):
            extra_jvm = list(extra_jvm) + [
                "-XX:CompileCommand=quiet",
                "-XX:CompileCommand=exclude,mcbridge/agent/*.*",
            ]
    chain = load_chain(game_dir, version_id)
    rv = merge_chain(chain, game_dir)

    # 版本 json 可能已经写死了一条 -javaagent:...mcbridge-agent.jar=...。
    # 测试脚本再传自己的 agent 时，两条会同时进 JVM；Agent.premain 会让
    # 第一条独占，第二条直接退出，结果测到的还是旧 agent、旧 mods 目录。
    # 显式传入 agent 时以显式那条为准，把 json 里的旧 agent 去掉。
    if extra_jvm and any("mcbridge-agent.jar" in a for a in extra_jvm):
        rv.jvm_args = [
            a for a in rv.jvm_args
            if not (isinstance(a, str) and a.startswith("-javaagent:")
                    and "mcbridge-agent.jar" in a)
        ]

    sep = os.pathsep
    natives_dir = game_dir / "natives" / version_id
    natives_path = natives_target(rv, natives_dir)
    libraries_dir = game_dir / "libraries"
    assets_dir = game_dir / "assets"

    missing: list[Path] = []
    ensure_natives(rv, game_dir, natives_path, missing)

    cp_entries: list[str] = []
    for lib in rv.libraries:
        if not library_allowed(lib):
            continue
        if is_native(lib):
            continue  # natives 包整体不进 classpath，只解压到 natives 目录
        p = libraries_dir / artifact_path(lib)
        if not p.exists():
            missing.append(p)
            continue
        cp_entries.append(str(p))

    if rv.client_jar:
        cp_entries.append(str(rv.client_jar))
    elif not any("minecraft" in c for c in cp_entries):
        missing.append(game_dir / "versions" / version_id / f"{version_id}.jar")

    if uuid is None:
        # 离线 UUID：和原版启动器同样的算法
        import hashlib
        md5 = hashlib.md5(f"OfflinePlayer:{username}".encode()).hexdigest()
        uuid = f"{md5[:8]}-{md5[8:12]}-{md5[12:16]}-{md5[16:20]}-{md5[20:]}"
        user_type = "legacy"
        token = "0"
    else:
        user_type = "msa"

    table = {
        "auth_player_name": username,
        "version_name": rv.id,
        "version_type": rv.version_type,
        "game_directory": str(game_dir),
        "assets_root": str(assets_dir),
        "assets_index_name": rv.assets_index,
        "auth_uuid": uuid,
        "auth_access_token": token,
        "auth_session": f"token:{token}:{uuid}",
        "user_type": user_type,
        "user_properties": "{}",
        "clientid": "",
        "auth_xuid": "",
        "classpath": sep.join(cp_entries),
        "classpath_separator": sep,
        "natives_directory": str(natives_dir),
        "library_directory": str(libraries_dir),
        "launcher_name": "CrossLoader",
        "launcher_version": "1.0.0",
        "resolution_width": "854",
        "resolution_height": "480",
        "quickPlayPath": "",
        "quickPlaySingleplayer": "",
        "quickPlayMultiplayer": "",
        "quickPlayRealms": "",
    }

    unknown: list[str] = []

    # 版本 json 自己带 -Djava.library.path 就听它的（指向 natives 子目录）；
    # 老版本没有这一项，才补一个指向解压目录。
    has_lib_path = any(
        isinstance(a, str) and a.startswith("-Djava.library.path=") for a in rv.jvm_args
    )
    jvm_template: list = []
    if not has_lib_path:
        jvm_template.append(f"-Djava.library.path={natives_path}")
    jvm_template.append("-Dminecraft.launcher.brand=CrossLoader")
    jvm_template.append("-Dminecraft.launcher.version=1.0.0")
    jvm_template.extend(fix_module_path(list(rv.jvm_args), sep))
    jvm_template.extend(extra_jvm or [])
    # 内存：用户显式指定才覆盖；否则尊重 json 的 default-user-jvm（26.x 推荐 4G）；
    # 两者都没有才补一个保守值。
    if max_memory:
        jvm_template.append(f"-Xmx{max_memory}")
    elif not _has_xmx(rv.jvm_args):
        jvm_template.append("-Xmx2G")

    game_args: list[str]
    if rv.legacy_args:
        import shlex
        game_args = [substitute(a, table, unknown) for a in shlex.split(rv.legacy_args)]
        game_args = _drop_empty_flags(game_args)
    else:
        game_args = _drop_empty_flags(_flatten_args(rv.game_args, table, unknown))
    game_args.extend(extra_game or [])

    jvm_final = _flatten_args(jvm_template, table, unknown)

    exe = java or find_java(rv.java_major)
    argv = [exe, *jvm_final, rv.main_class, *game_args]

    if unknown:
        # 未知占位符保留原样，Java 会当作普通参数，通常无害但值得提醒
        pass

    return argv, rv, missing


# ---------------------------------------------------------------- java 运行时

def find_java(major: int) -> str:
    """优先用 .minecraft/runtime 里的版本，其次 JAVA_HOME，最后 PATH。"""
    base = Path(os.environ.get("APPDATA") or Path.home() / "AppData/Roaming") / ".minecraft" / "runtime"
    if base.exists():
        for cand in base.rglob("java.exe" if os_name() == "windows" else "java"):
            if _java_major(cand) == major:
                return str(cand)
    home = os.environ.get("JAVA_HOME")
    if home:
        exe = Path(home) / "bin" / ("java.exe" if os_name() == "windows" else "java")
        if exe.exists():
            return str(exe)
    which = "javaw" if os_name() == "windows" else "java"
    found = __import__("shutil").which(which) or __import__("shutil").which("java")
    if found:
        return found
    raise LaunchError("找不到可用的 Java 运行时，请用 --java 指定 javaw.exe 路径")


def _java_major(exe: Path) -> int | None:
    try:
        out = subprocess.run(
            [str(exe), "-version"], capture_output=True, text=True, timeout=10,
            creationflags=0x08000000 if os_name() == "windows" else 0,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    text = (out.stderr or "") + (out.stdout or "")
    m = re.search(r'version "(\d+)', text)
    return int(m.group(1)) if m else None


def java_version_of(exe: str) -> int | None:
    return _java_major(Path(exe))


def run(argv: list[str], game_dir: Path, wait: bool = False) -> subprocess.Popen:
    creationflags = 0
    if os_name() == "windows":
        creationflags = 0x00000200  # CREATE_NEW_PROCESS_GROUP，避免 Ctrl+C 传给游戏
    # 子进程的输出绝不能继承本进程的 stdout。MC 会一直往 stdout 打日志，
    # 一旦没人读（本进程先退出、或调用方只收一次输出就收工），管道缓冲区
    # 写满后日志线程就阻塞在 write()，而它此刻握着 log4j 的输出锁 —— 于是
    # 所有想打日志的线程（包括 Render thread）一起冻住：窗口出来了、CPU
    # 却不动、latest.log 停在半路。实测踩到过，统一落到文件里最稳。
    log_dir = game_dir / "logs"
    log_dir.mkdir(parents=True, exist_ok=True)
    sink = open(log_dir / "launcher-stdout.log", "ab")
    proc = subprocess.Popen(
        argv,
        cwd=str(game_dir),
        creationflags=creationflags,
        stdin=subprocess.DEVNULL,
        stdout=sink,
        stderr=subprocess.STDOUT,
    )
    sink.close()  # 句柄已复制给子进程，这里只关 Python 侧那一份
    if wait:
        proc.wait()
    return proc


__all__ = [
    "LaunchError", "ResolvedVersion", "build", "run", "find_java",
    "java_version_of", "parse_coord", "coord_to_path", "artifact_path", "artifact_url",
    "is_native", "native_classifier", "natives_target",
]
