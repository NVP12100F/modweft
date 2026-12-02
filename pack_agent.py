# 把 agent 和 bridgemap 的 class 打进一个带 Premain-Class 的 jar。
# 用 -javaagent 启动时，JVM 会读 MANIFEST 里的 Premain-Class 并调它的 premain。
import pathlib
import sys
import zipfile

MANIFEST = (
    "Manifest-Version: 1.0\r\n"
    "Premain-Class: mcbridge.agent.Agent\r\n"
    "Can-Retransform-Classes: true\r\n"
    "Can-Redefine-Classes: true\r\n"
    "\r\n"
)


def main() -> int:
    root = pathlib.Path(sys.argv[1])
    out = pathlib.Path(sys.argv[2])

    # fabricstub 里是 net.fabricmc 的桩类，跟着 agent 一起进 bootstrap
    # fabricapi 是最小 Fabric API 运行期桩：它要引用 Minecraft 的类，
    # 所以只能放 system loader 能看见的 agent jar，不能塞进 bootstrap 的 stubs。
    bases = [root / "out" / "agent", root / "out" / "bridgemap", root / "out" / "fabricapi",
             root / "out" / "forgeapi"]
    stubs = root / "out" / "fabricstub"
    for base in bases + [stubs]:
        if not base.is_dir():
            print(f"missing classes: {base}")
            return 1

    out.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("META-INF/MANIFEST.MF", MANIFEST)
        for base in bases:
            for p in base.rglob("*.class"):
                z.write(p, p.relative_to(base).as_posix())
                count += 1
    print(f"agent jar: {out}  ({count} classes)")

    # 桩必须单独一个 jar。它要进 bootstrap，而 agent 自己绝不能跟着进 ——
    # 一旦 Agent 也进了 bootstrap，Agent$MainTransformer 就会在 bootstrap、
    # Agent 在 app，两个 loader 之间互相看不见，premain 当场 IllegalAccessError。
    #
    # mixinstub 也塞进去：真 Mixin 模组的处理方法签名里有 CallbackInfo，
    # 类一加载 JVM 就会去解析这些方法描述符里的类型。真实环境里 org.spongepowered.asm
    # 由 Mixin 库提供，这里就由我们的桩提供 —— 否则处理类连 loadClass 都过不去。
    stub_dirs = [stubs, root / "out" / "mixinstub"]
    stub_jar = out.with_name("mcbridge-stubs.jar")
    n = 0
    with zipfile.ZipFile(stub_jar, "w", zipfile.ZIP_DEFLATED) as z:
        for base in stub_dirs:
            if not base.is_dir():
                print(f"missing stub classes: {base}")
                return 1
            for p in base.rglob("*.class"):
                z.write(p, p.relative_to(base).as_posix())
                n += 1
    print(f"stub jar:  {stub_jar}  ({n} classes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
