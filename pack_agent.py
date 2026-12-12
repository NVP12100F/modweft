# 把 agent、bridgemap 和真实 Mixin 依赖打进一个带 Premain-Class 的 jar。
# 用 -javaagent 启动时，JVM 会读 MANIFEST 里的 Premain-Class 并调它的 premain。
import os
import pathlib
import sys
import zipfile

MANIFEST = (
    "Manifest-Version: 1.0\r\n"
    "Premain-Class: mcbridge.agent.Agent\r\n"
    "Can-Retransform-Classes: true\r\n"
    "Can-Redefine-Classes: true\r\n"
    "\r\n"
    # Mixin 通过 Class.getPackage().getImplementationVersion() 识别 ASM 9.10.1；
    # 把 ASM 合并进 agent 后如果没有这段，它只能看到 ASM9 常量，误判成 9.0，
    # 于是拒绝 JAVA_21 的 mixin 配置。
    "Name: org/objectweb/asm/\r\n"
    "Implementation-Title: ASM\r\n"
    "Implementation-Version: 9.10.1\r\n"
    "Specification-Version: 9.10\r\n"
    "\r\n"
)

# 依赖 jar 里这些条目不能重复塞进 agent jar：清单由 agent 自己提供，
# 签名文件在合并后会失效，module-info 会让合并 jar 变成模块。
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
            # Mixin 自带的 service 文件指向 LaunchWrapper / ModLauncher 实现；
            # 这两个平台 ModWeft 都没有。统一换成自己的全局属性服务。
            if name.startswith("META-INF/services/"):
                continue
            if name in seen:
                continue
            seen.add(name)
            z.writestr(name, src.read(name))


def main() -> int:
    root = pathlib.Path(sys.argv[1])
    out = pathlib.Path(sys.argv[2])
    deps = []
    if len(sys.argv) > 3 and sys.argv[3].strip():
        deps = [p for p in sys.argv[3].split(";") if p.strip()]

    # fabricstub 里是 net.fabricmc 的桩类，跟着 agent 一起进 bootstrap
    # fabricapi 是最小 Fabric API 运行期桩：它要引用 Minecraft 的类，
    # 所以只能放 system loader 能看见的 agent jar，不能塞进 bootstrap 的 stubs。
    # meta 模式由真实 Fabric Loader 加载 fabric-api：再把这些桩塞进 system
    # loader 会遮蔽真实 API（例如 PlayerBlockBreakEvents.CANCELED 不存在）。
    meta_only = os.environ.get("MCBRIDGE_PACK_META") == "1"
    bases = [root / "out" / "agent", root / "out" / "bridgemap"]
    if not meta_only:
        bases += [root / "out" / "fabricapi", root / "out" / "forgeapi"]
    bases += [root / "out" / "meta"]
    stubs = root / "out" / "fabricstub"
    for base in bases + [stubs]:
        if not base.is_dir():
            print(f"missing classes: {base}")
            return 1

    out.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    seen = set()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("META-INF/MANIFEST.MF", MANIFEST)
        seen.add("META-INF/MANIFEST.MF")
        for base in bases:
            for p in base.rglob("*.class"):
                rel = p.relative_to(base).as_posix()
                if rel in seen:
                    continue
                seen.add(rel)
                z.write(p, rel)
                count += 1
        # Agent 自己也有 Mixin 配置：原版 LoadingOverlay 的 TAIL 字标注入。
        # 这份配置只对 agent 生效，不占模组的 META-INF 命名空间。
        agent_cfg = root / "src" / "agent" / "res" / "modweft_agent.mixins.json"
        if agent_cfg.is_file():
            z.writestr("modweft_agent.mixins.json", agent_cfg.read_bytes())
            seen.add("modweft_agent.mixins.json")
        # 真实 SpongePowered Mixin / ASM / MixinExtras。它们必须在 system loader，
        # 模组的 URLClassLoader 以 system 为 parent，才能看见 Mixin 注解和 transformer。
        for dep in deps:
            add_jar(z, dep, seen)
            count += 1
        # Mixin 的 ServiceLoader 需要一个 IGlobalPropertyService；默认实现一个走
        # LaunchWrapper、一个走 ModLauncher，ModWeft 都没有，所以显式提供。
        service = "META-INF/services/org.spongepowered.asm.service.IGlobalPropertyService"
        if service not in seen:
            z.writestr(service, "mcbridge.agent.mixin.ModWeftGlobalPropertyService\n")
            seen.add(service)
    print(f"agent jar: {out}  ({count} classes + {len(deps)} dependency jars)")

    # 桩必须单独一个 jar。它要进 bootstrap，而 agent 自己绝不能跟着进 ——
    # 一旦 Agent 也进了 bootstrap，Agent$MainTransformer 就会在 bootstrap、
    # Agent 在 app，两个 loader 之间互相看不见，premain 当场 IllegalAccessError。
    #
    # 真实 Mixin 已经打进 agent jar；bootstrap 里不能再放 org.spongepowered /
    # com.llamalad7 的桩，否则父加载器会抢先返回这些桩，真实 Mixin 永远加载不到。
    # Forge/NeoForge 的 @Mod 注解仍然需要留在 bootstrap。
    stub_dirs = [stubs, root / "out" / "mixinstub"]
    stub_jar = out.with_name("mcbridge-stubs.jar")
    n = 0
    with zipfile.ZipFile(stub_jar, "w", zipfile.ZIP_DEFLATED) as z:
        for base in stub_dirs:
            if not base.is_dir():
                print(f"missing stub classes: {base}")
                return 1
            for p in base.rglob("*.class"):
                rel = p.relative_to(base).as_posix()
                if rel.startswith("org/spongepowered/") or rel.startswith("com/llamalad7/"):
                    continue
                z.write(p, rel)
                n += 1
    print(f"stub jar:  {stub_jar}  ({n} classes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
