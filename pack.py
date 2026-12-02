"""把编译产物和资源目录打成一个 jar，模拟真实的 Fabric 模组包结构。

用法: python pack.py <classDir> <resDir> <outJar> [nestedJarPath nestedEntryName]

resDir 传 "-" 表示这个 jar 没有资源目录（只打 class）。
给了 nestedJarPath / nestedEntryName 时，会把整份 jar 原样塞进目标 jar 的那个条目，
用来造"jar-in-jar"（fabric.mod.json 的 "jars": [{"file": "..."}]）。
"""

import sys
import zipfile
from pathlib import Path


def pack(class_dir: str, res_dir: str, out_jar: str,
         nested_jar: str | None = None, nested_entry: str | None = None) -> None:
    classes = Path(class_dir)
    out = Path(out_jar)
    out.parent.mkdir(parents=True, exist_ok=True)

    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        for path in sorted(classes.rglob("*.class")):
            zf.write(path, path.relative_to(classes).as_posix())
        if res_dir != "-":
            resources = Path(res_dir)
            for path in sorted(resources.rglob("*")):
                if path.is_file():
                    zf.write(path, path.relative_to(resources).as_posix())
        if nested_jar and nested_entry:
            zf.write(nested_jar, nested_entry)

    extra = f"（含嵌套 {nested_entry}）" if nested_entry else ""
    print(f"  打包 {out.name}{extra}")


if __name__ == "__main__":
    if len(sys.argv) not in (4, 6):
        print("用法: python pack.py <classDir> <resDir> <outJar> [nestedJarPath nestedEntryName]")
        raise SystemExit(2)
    pack(*sys.argv[1:])
