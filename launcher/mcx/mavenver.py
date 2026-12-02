"""
mcx.mavenver —— 版本约束求值

三种加载器对"我能跑在哪个 Minecraft 版本"的表达方式不兼容：

  * Forge / NeoForge (mods.toml) 用 Maven 区间:
        [1.20.1,1.21)      [47,)      (,1.16]      [1.20.1]
  * Fabric (fabric.mod.json) 用 npm 风格的谓词:
        >=1.20.1 <1.21     ~1.20.1    ^1.20    1.20.x    *    a || b

本模块把两套语法都实现出来，输出统一的是/否。
版本比较遵循 Maven 的 qualifier 顺序，并兼容 SemVer 的
"预发布版小于正式版"规则（1.20.1-pre1 < 1.20.1）。
"""

from __future__ import annotations

import re

_TOKEN_RE = re.compile(r"\d+|[A-Za-z]+")

# Maven 版本的限定词权重：越小越"早"。未列出的词条排在最后。
_QUALIFIER = {
    "alpha": -5, "a": -5,
    "beta": -4, "b": -4,
    "milestone": -3, "m": -3,
    "rc": -2, "cr": -2, "pre": -2, "preview": -2,
    "snapshot": -1, "dev": -1,
    "final": 0, "ga": 0, "release": 0,
    "sp": 1,
}

_NUM, _STR = 0, 1


def _tokenize(text: str) -> list[tuple[int, object]]:
    """把版本串切成交替的数字段/字母段。"""
    out: list[tuple[int, object]] = []
    for tok in _TOKEN_RE.findall(text):
        if tok.isdigit():
            out.append((_NUM, int(tok)))
        else:
            out.append((_STR, tok.lower()))
    return out


def _cmp_token(x: tuple[int, object], y: tuple[int, object]) -> int:
    if x[0] == _NUM and y[0] == _NUM:
        return (x[1] > y[1]) - (x[1] < y[1])  # type: ignore[operator]
    if x[0] == _STR and y[0] == _STR:
        rx = _QUALIFIER.get(x[1])  # type: ignore[arg-type]
        ry = _QUALIFIER.get(y[1])  # type: ignore[arg-type]
        if rx is None and ry is None:
            return (x[1] > y[1]) - (x[1] < y[1])  # type: ignore[operator]
        rx = 2 if rx is None else rx
        ry = 2 if ry is None else ry
        return (rx > ry) - (rx < ry)
    # 数字段永远大于字母段：1.20.1 > 1.20.1-beta
    return 1 if x[0] == _NUM else -1


def _tail_cmp(rest: list[tuple[int, object]]) -> int:
    """一方是另一方的前缀时，谁更大。

    剩余部分全是 0 的尾部视为相等（1.20 == 1.20.0）。
    剩余部分以字母开头 => 这一方多出来的是预发布标记，所以它更小。
    剩余部分以数字开头 => 这一方多出来的是后补的修订号，所以它更大。
    """
    if not rest:
        return 0
    if all(t[0] == _NUM and t[1] == 0 for t in rest):
        return 0
    return -1 if rest[0][0] == _STR else 1


def compare(a: str, b: str) -> int:
    """返回 -1 / 0 / 1，语义同 cmp。"""
    ta, tb = _tokenize(a), _tokenize(b)
    for i in range(max(len(ta), len(tb))):
        if i >= len(ta):
            return -_tail_cmp(tb[i:])
        if i >= len(tb):
            return _tail_cmp(ta[i:])
        c = _cmp_token(ta[i], tb[i])
        if c:
            return c
    return 0


def _numeric(text: str) -> tuple[int, ...]:
    return tuple(int(x) for x in re.findall(r"\d+", text))


def _tilde_upper(val: str) -> tuple[int, ...] | None:
    """~1.2.3 -> 1.3    ~1.2 -> 1.3    ~1 -> 2"""
    n = _numeric(val)
    if not n:
        return None
    if len(n) == 1:
        return (n[0] + 1,)
    if len(n) == 2:
        return (n[0], n[1] + 1)
    return n[:-2] + (n[-2] + 1,)


def _caret_upper(val: str) -> tuple[int, ...] | None:
    """^1.2.3 -> 2.0.0    ^0.2.3 -> 0.3.0    ^0.0.3 -> 0.0.4"""
    n = _numeric(val)
    if not n:
        return None
    for i, part in enumerate(n):
        if part != 0:
            return n[:i] + (part + 1,)
    return n + (1,)


def _below(version: str, upper: tuple[int, ...]) -> bool:
    return compare(version, ".".join(str(x) for x in upper)) < 0


# ---------------------------------------------------------------- Maven 语法

_RANGE_RE = re.compile(r"^([\[(])\s*([^,]*?)\s*,\s*([^,]*?)\s*([\])])$")
_PIN_RE = re.compile(r"^\[\s*([^,\]]+?)\s*\]$")


def satisfies_maven(version: str, spec: str) -> bool:
    """[1.20.1,1.21) 这类写法；裸版本按精确匹配处理。"""
    spec = spec.strip()
    if spec in ("", "*"):
        return True

    m = _PIN_RE.match(spec)
    if m:
        return compare(version, m.group(1)) == 0

    m = _RANGE_RE.match(spec)
    if not m:
        return compare(version, spec) == 0

    lo_inc = m.group(1) == "["
    hi_inc = m.group(4) == "]"
    lo, hi = m.group(2), m.group(3)

    if lo:
        c = compare(version, lo)
        if c < 0 or (c == 0 and not lo_inc):
            return False
    if hi:
        c = compare(version, hi)
        if c > 0 or (c == 0 and not hi_inc):
            return False
    return True


# --------------------------------------------------------------- Fabric 语法

_PRED_RE = re.compile(r"(>=|<=|>|<|=|~|\^)?\s*([0-9A-Za-z_.+\-xX*]+)")


def _match_x_wildcard(version: str, val: str) -> bool:
    """1.20.x 这种写法：按数值前缀匹配。"""
    prefix = val.lower().split("x")[0].rstrip(".")
    if not prefix:
        return True
    return _numeric(version)[: len(_numeric(prefix))] == _numeric(prefix)


def _conjunction(version: str, text: str) -> bool:
    for op, val in _PRED_RE.findall(text):
        if val in ("*", "any"):
            continue
        low = val.lower()
        if "x" in low and not re.search(r"[a-wyz]", low):
            if not _match_x_wildcard(version, low):
                return False
            continue

        c = compare(version, val)
        if op in ("", "="):
            if c != 0:
                return False
        elif op == ">=":
            if c < 0:
                return False
        elif op == ">":
            if c <= 0:
                return False
        elif op == "<=":
            if c > 0:
                return False
        elif op == "<":
            if c >= 0:
                return False
        elif op == "~":
            upper = _tilde_upper(val)
            if c < 0 or (upper is not None and not _below(version, upper)):
                return False
        elif op == "^":
            upper = _caret_upper(val)
            if c < 0 or (upper is not None and not _below(version, upper)):
                return False
    return True


def satisfies_fabric(version: str, spec: str) -> bool:
    spec = spec.strip()
    if spec in ("", "*"):
        return True
    for alt in spec.split("||"):
        if _conjunction(version, alt.strip()):
            return True
    return False


# ------------------------------------------------------------------ 统一入口

def satisfies(version: str, spec: str | None, scheme: str = "auto") -> bool:
    """scheme: 'maven' | 'fabric' | 'auto'。auto 依据首字符猜。"""
    if not version:
        return False
    if spec is None:
        return True
    spec = spec.strip()
    if spec in ("", "*", "any"):
        return True
    if scheme == "auto":
        scheme = "maven" if spec[0] in "[(" else "fabric"
    if scheme == "maven":
        return satisfies_maven(version, spec)
    return satisfies_fabric(version, spec)


def candidates(specs: list[str], scheme: str = "auto") -> list[str]:
    """从一组约束里抽出所有可能的 MC 版本候选，用于求交集。

    只做启发式：把每个 spec 出现的版本号都当候选，再逐个验证。
    对 [1.20,1.21) 这种区间，端点本身也要参与验证，
    所以额外补上 "下界 - 1 个补丁号" 之外的天然候选由调用方负责。
    """
    found: list[str] = []
    for spec in specs:
        for m in re.finditer(r"\d+\.\d+(?:\.\d+)?", spec or ""):
            if m.group(0) not in found:
                found.append(m.group(0))
    return found


__all__ = [
    "compare",
    "satisfies",
    "satisfies_maven",
    "satisfies_fabric",
    "candidates",
]
