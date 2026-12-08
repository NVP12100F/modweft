# 把 fabricguest 的类和 ASM 依赖打进独立 guest jar。
# 这个 jar 不放进 -javaagent 的 classpath，由 FabricBootstrapAgent 用
# URLClassLoader(parent=platform) 加载，因此它自己的 ASM 与 Fabric 的 ASM 隔离。
import pathlib
import sys
import zipfile

SKIP_PREFIXES = ("META-INF/MANIFEST.MF", "META-INF/INDEX.LIST")
SKIP_SUFFIXES = (".SF", ".RSA", ".DSA")
SKIP_EXACT = ("module-info.class",)


def add_jar(z, jar_path, seen):
    jar_path = pathlib.Path(jar_path)
    if not jar_path.is_file():
        raise FileNotFoundError(jar_path)
    with zipfile.ZipFile(jar_path) as src:
        for info in src.infolist():
            name = info.filename
            if name.endswith("/") or name in SKIP_EXACT:
                continue
            if name.startswith(SKIP_PREFIXES) or name.endswith(SKIP_SUFFIXES):
                continue
            if name.startswith("META-INF/versions/") and name.endswith("module-info.class"):
                continue
            if name.startswith("META-INF/services/"):
                continue
            if name in seen:
                continue
            seen.add(name)
            z.writestr(name, src.read(name))


def main() -> int:
    src_dir = pathlib.Path(sys.argv[1])
    out = pathlib.Path(sys.argv[2])
    deps = [p for p in sys.argv[3].split(";") if p.strip()] if len(sys.argv) > 3 else []

    if not src_dir.is_dir():
        print(f"missing classes: {src_dir}")
        return 1

    out.parent.mkdir(parents=True, exist_ok=True)
    seen = set()
    count = 0
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for p in src_dir.rglob("*.class"):
            rel = p.relative_to(src_dir).as_posix()
            if rel in seen:
                continue
            seen.add(rel)
            z.write(p, rel)
            count += 1
        for dep in deps:
            add_jar(z, dep, seen)
            count += 1
    print(f"fabric guest jar: {out}  ({count} classes + {len(deps)} dependency jars)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
