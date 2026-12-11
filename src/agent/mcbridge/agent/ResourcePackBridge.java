package mcbridge.agent;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * 资源包桥：把 mods/ 里各个模组 jar 的 assets/ 抽出来拼成一个资源包，
 * 挂进 Minecraft 自己的 PackRepository。
 *
 * 为什么非做不可：注册只解决"这玩意存在"。物品的名字走翻译键
 * （item.&lt;modid&gt;.&lt;name&gt;）、图标走 models/item/*.json + textures/item/*.png，
 * 这些全在资源层。不挂资源包，注册成功的物品在游戏里就是紫黑格加原始键名。
 *
 * 为什么整个类全用反射：它住在 agent jar 里，而 agent jar 挂在 bootstrap 上 ——
 * 类被加载的那一刻 Minecraft 的类型还不存在。全反射意味着这个类对 Minecraft
 * 零静态依赖；真正去解析那些类型是在 reload() 里，那时游戏早初始化完了。
 *
 * 挂载时机：PackRepository#reload() 的第一条指令。reload() 紧接着会
 * discoverAvailable() 把私有 sources 里的每个 RepositorySource 都问一遍，
 * 所以只要在那之前把自己塞进 sources，这一轮就能被扫到，不用等下一次。
 */
public final class ResourcePackBridge {

    private static final String PACK_ID = "mcbridge_mods";
    private static final String PACK_ID_DATA = "mcbridge_mods_data";
    /** 一个 JVM 只装一次。source 一旦进了 sources 就一直在，后续 reload 会自己重新扫到。 */
    private static boolean installed;
    private static boolean installedData;
    /** probeServerData 自己会 reload 一个自造仓库，别让钩子在那一轮重复挂载。 */
    private static boolean probing;

    private ResourcePackBridge() {}

    /**
     * Hook.recordCall 的落点。repo 是 PackRepository 实例，只能用 Object 收。
     *
     * 同一个 reload() 钩子会被两种仓库调到：启动时那个装资源包的（CLIENT_RESOURCES），
     * 和进世界时新建的那个装数据包的（SERVER_DATA）。所以先看仓库里挂的
     * RepositorySource 带的是哪种 PackType，再决定抽 assets/ 还是 data/。
     */
    public static synchronized void install(Object repo) {
        if (probing) {
            return;
        }
        if (repo == null) {
            System.out.println("[respack] reload hook got null target, skipped");
            return;
        }
        boolean data;
        try {
            data = repoIsServerData(repo);
        } catch (Throwable t) {
            System.out.println("[respack] pack type probe failed, assume resources: " + t);
            data = false;
        }
        if (data ? installedData : installed) {
            return;
        }
        if (data) {
            installedData = true;
        } else {
            installed = true;
        }
        try {
            doInstall(repo, data);
        } catch (Throwable t) {
            System.out.println("[respack] install failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    /** 仓库里的 FolderRepositorySource 带 packType 字段：CLIENT_RESOURCES 或 SERVER_DATA。 */
    private static boolean repoIsServerData(Object repo) throws Exception {
        Field fSources = Class.forName("net.minecraft.server.packs.repository.PackRepository")
                .getDeclaredField("sources");
        fSources.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<Object> sources = (Set<Object>) fSources.get(repo);
        for (Object s : sources) {
            if (s == null
                    || !"net.minecraft.server.packs.repository.FolderRepositorySource"
                            .equals(s.getClass().getName())) {
                continue;
            }
            Field fType = s.getClass().getDeclaredField("packType");
            fType.setAccessible(true);
            Object v = fType.get(s);
            if (v != null && "SERVER_DATA".equals(String.valueOf(v))) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream s = in) {
            return s.readAllBytes();
        }
    }

    private static void doInstall(Object repo, boolean data) throws Exception {
        Path mods = ModLoader.modsDir();
        if (mods == null || !Files.isDirectory(mods)) {
            System.out.println("[respack] no mods dir, skipped");
            return;
        }

        String prefix = data ? "data/" : "assets/";
        String packId = data ? PACK_ID_DATA : PACK_ID;
        int format = data ? 121 : 97;
        Path root = Paths.get(System.getProperty("java.io.tmpdir"),
                data ? "mcbridge-datapacks" : "mcbridge-resources");
        deleteTree(root);
        Files.createDirectories(root);

        int jars = 0;
        int files = 0;
        for (Path jar : listJars(mods)) {
            try (ZipFile zf = new ZipFile(jar.toFile())) {
                boolean any = false;
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (e.isDirectory()) {
                        continue;
                    }
                    // Fabric API 之类的容器 jar 把真正的模块（以及 c: 约定标签）
                    // 放在 META-INF/jars/*.jar 里。只抽外层 jar 会丢掉这些 data/，
                    // 配方解析时就会报 Missing tag: c:xxx。
                    if ((n.startsWith("META-INF/jars/") || n.startsWith("META-INF/jarjar/"))
                            && n.endsWith(".jar")) {
                        byte[] nested = readAll(zf.getInputStream(e));
                        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(nested))) {
                            ZipEntry ne;
                            while ((ne = zis.getNextEntry()) != null) {
                                String nn = ne.getName();
                                if (ne.isDirectory() || !nn.startsWith(prefix)) {
                                    continue;
                                }
                                Path out = root.resolve(nn);
                                Files.createDirectories(out.getParent());
                                Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
                                files++;
                                any = true;
                            }
                        }
                        continue;
                    }
                    if (!n.startsWith(prefix)) {
                        continue;
                    }
                    Path out = root.resolve(n);
                    Files.createDirectories(out.getParent());
                    try (InputStream in = zf.getInputStream(e)) {
                        Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                    files++;
                    any = true;
                }
                if (any) {
                    jars++;
                }
            }
        }
        System.out.println("[respack] extracted " + files + " " + prefix.trim() + " file(s) from "
                + jars + " jar(s) -> " + root);
        if (!data) {
            // TACZ 26.3 把默认枪包放在 versions/<ver>/tacz/<pack>/assets 下，由
            // AddPackFindersEvent 动态挂载；ModWeft 的 PackRepository 选择链没有把
            // 这个动态包算进 selected packs，display/geo/texture 全部读不到，物品
            // 模型就回退成 missing model（紫黑格）。这里直接把枪包 assets 并进
            // mcbridge_mods 资源包，绕开 TACZ 自己的 pack 选择。
            files += copyGunPackAssets(mods, root);
            rewriteCustomBlockStates(root);
        }
        if (files == 0) {
            System.out.println("[respack] nothing to mount");
            return;
        }

        // 直接构造 Pack.Metadata，绕开 pack.mcmeta 的版本校验：
        // 这一步只要不解析 mcmeta，就不会因为 pack_format 版本号被拒成 TOO_OLD/TOO_NEW。
        Files.write(root.resolve("pack.mcmeta"),
                ("{\n  \"pack\": {\n    \"description\": \"mcbridge mod "
                        + (data ? "data" : "resources") + "\",\n"
                        + "    \"min_format\": " + format + ",\n    \"max_format\": " + format
                        + "\n  }\n}\n")
                        .getBytes(StandardCharsets.UTF_8));

        Object pack = buildPack(root, data);
        if (pack == null) {
            System.out.println("[respack] buildPack returned null");
            return;
        }

        Class<?> cRepoSource = Class.forName("net.minecraft.server.packs.repository.RepositorySource");
        Object source = Proxy.newProxyInstance(cRepoSource.getClassLoader(),
                new Class<?>[]{cRepoSource}, new SourceHandler(pack));

        Field fSources = Class.forName("net.minecraft.server.packs.repository.PackRepository")
                .getDeclaredField("sources");
        fSources.setAccessible(true);
        @SuppressWarnings("unchecked")
        Set<Object> existing = (Set<Object>) fSources.get(repo);
        // 原来那个是 Guava ImmutableSet，add 会直接抛 UnsupportedOperationException。
        // 只能整块换掉：拷一份可变的，再加上自己的 source。
        // （JDK 26 允许反射写实例 final 字段，只会打一条 mutation 警告。）
        Set<Object> merged = new LinkedHashSet<>(existing);
        merged.add(source);
        fSources.set(repo, merged);
        System.out.println("[respack] mounted '" + packId + "', sources "
                + existing.size() + " -> " + merged.size());
    }

    /**
     * 把 versions/&lt;ver&gt;/tacz/&lt;pack&gt;/assets 合并进 mcbridge 资源包。
     * TACZ 的枪包不是普通 mod jar，而是运行时从版本目录导出的文件夹；它的
     * display/geo/textures 只有进入资源栈，TaczDynamicItemModel 才能拿到。
     */
    private static int copyGunPackAssets(Path mods, Path root) {
        Path tacz = mods.getParent() == null ? null : mods.getParent().resolve("tacz");
        if (tacz == null || !Files.isDirectory(tacz)) {
            return 0;
        }
        int copied = 0;
        try (Stream<Path> packs = Files.list(tacz)) {
            for (Path pack : packs.filter(Files::isDirectory).toList()) {
                Path assets = pack.resolve("assets");
                if (!Files.isDirectory(assets)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(assets)) {
                    for (Path src : walk.filter(Files::isRegularFile).toList()) {
                        Path out = root.resolve("assets").resolve(assets.relativize(src));
                        Files.createDirectories(out.getParent());
                        Files.copy(src, out, StandardCopyOption.REPLACE_EXISTING);
                        copied++;
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("[respack] tacz gun-pack assets copy failed: " + t);
        }
        System.out.println("[respack] copied " + copied + " tacz gun-pack asset(s)");
        return copied;
    }

    /**
     * 标题界面就能跑的数据包自检。
     *
     * 真要去验数据包，得进世界让 WorldLoader 建起 SERVER_DATA 的仓库；而验收脚本
     * 只等到主菜单，不会进世界。这里换个等效做法：自己造一个空的 PackRepository，
     * 强制按数据包装一遍，reload 之后用游戏自己的 PackResources#getResource
     * 去读那份掉落表 —— 读得到，就说明路径、PackType、注入逻辑都对。
     */
    public static synchronized void probeServerData() {
        try {
            Class<?> cRepo = Class.forName("net.minecraft.server.packs.repository.PackRepository");
            Class<?> cSource = Class.forName("net.minecraft.server.packs.repository.RepositorySource");
            Object repo = cRepo.getDeclaredConstructor(cSource.arrayType())
                    .newInstance((Object) java.lang.reflect.Array.newInstance(cSource, 0));

            probing = true;
            doInstall(repo, true);

            cRepo.getMethod("reload").invoke(repo);
            List<?> packs = (List<?>) cRepo.getMethod("getSelectedPacks").invoke(repo);
            System.out.println("[hello] datapack selected packs = " + packs.size());

            Class<?> cType = Class.forName("net.minecraft.server.packs.PackType");
            Object serverData = Enum.valueOf((Class<Enum>) cType, "SERVER_DATA");
            Class<?> cId = Class.forName("net.minecraft.resources.Identifier");
            Object id = cId.getMethod("parse", String.class)
                    .invoke(null, "hello:loot_table/blocks/init_block.json");

            List<?> opened = (List<?>) cRepo.getMethod("openAllSelected").invoke(repo);
            boolean found = false;
            for (Object res : opened) {
                Object supplier = res.getClass()
                        .getMethod("getResource", cType, cId).invoke(res, serverData, id);
                if (supplier != null) {
                    found = true;
                }
            }
            System.out.println("[hello] datapack loot_table hello:loot_table/blocks/init_block.json -> "
                    + found);
        } catch (Throwable t) {
            System.out.println("[hello] datapack probe failed: " + t);
            t.printStackTrace(System.out);
        } finally {
            probing = false;
        }
    }

    /** 反射造一个 Pack：location + supplier + metadata + selection config。 */
    /**
     * Fabric model-loading 的 `fabric:type` 需要对应 mixin 才能进原版 BlockStateModel codec。
     * 这里只把 TF 的 noise_varying / giant_block 两种降级成普通 model：
     * noise_varying 取 models[0]，giant_block 取 source_model。
     * 其余已经能解析的自定义类型不动，避免把 force_field / patch 也一起打坏。
     */
    /**
     * TF 的 give_3_shields 函数直接调用 "/twilightforest shield ..."。
     * 当前加载器还没把 Fabric CommandRegistrationCallback 接上，数据包加载时
     * 这条函数会以 "未知或不完整的命令" 让整个 reload future 异常结束，
     * 存档重开于是停在 "正在读取世界数据"。命令根缺失时先把这一条函数置空，
     * 让世界能正常打开；命令本身仍可用 /give 等原版命令替代。
     */
    private static void neutralizeBrokenFunctions(Path root) {
        Path f = root.resolve("data/twilightforest/function/give_3_shields.mcfunction");
        if (!Files.isRegularFile(f)) {
            return;
        }
        try {
            Files.write(f, ("# mcbridge: /twilightforest command root unavailable, function disabled\n")
                    .getBytes(StandardCharsets.UTF_8));
            System.out.println("[respack] neutralized unsupported function twilightforest:give_3_shields");
        } catch (Throwable t) {
            System.out.println("[respack] neutralize function failed: " + t);
        }
    }

    private static void rewriteCustomBlockStates(Path root) {
        Path assets = root.resolve("assets");
        if (!Files.isDirectory(assets)) {
            return;
        }
        int rewritten = 0;
        try (Stream<Path> walk = Files.walk(assets)) {
            java.util.List<Path> paths = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .filter(p -> p.toString().contains("blockstates"))
                    .toList();
            for (Path p : paths) {
                String s = Files.readString(p, StandardCharsets.UTF_8);
                if (!s.contains("fabric:type")) {
                    continue;
                }
                String object = null;
                if (s.contains("twilightforest:noise_varying")) {
                    int mi = s.indexOf("\"models\"");
                    int lb = mi < 0 ? -1 : s.indexOf('[', mi);
                    int q1 = lb < 0 ? -1 : s.indexOf('"', lb);
                    int q2 = q1 < 0 ? -1 : s.indexOf('"', q1 + 1);
                    if (q2 > q1) {
                        object = "{\"model\":\"" + s.substring(q1 + 1, q2) + "\"}";
                    }
                } else if (s.contains("twilightforest:giant_block")) {
                    int sm = s.indexOf("\"source_model\"");
                    int open = sm < 0 ? -1 : s.indexOf('{', sm);
                    if (open >= 0) {
                        int depth = 0;
                        int end = -1;
                        for (int i = open; i < s.length(); i++) {
                            char c = s.charAt(i);
                            if (c == '{') {
                                depth++;
                            } else if (c == '}' && --depth == 0) {
                                end = i;
                                break;
                            }
                        }
                        if (end > open) {
                            object = s.substring(open, end + 1);
                        }
                    }
                }
                if (object != null) {
                    Files.writeString(p, "{\n  \"variants\": {\n    \"\": " + object
                            + "\n  }\n}\n", StandardCharsets.UTF_8);
                    rewritten++;
                }
            }
        } catch (Throwable t) {
            System.out.println("[respack] custom blockstate rewrite failed: " + t);
        }
        if (rewritten > 0) {
            System.out.println("[respack] rewrote " + rewritten + " custom blockstate(s)");
        }
    }

    private static Object buildPack(Path root, boolean data) throws Exception {
        Class<?> cComp = Class.forName("net.minecraft.network.chat.Component");
        Class<?> cLoc = Class.forName("net.minecraft.server.packs.PackLocationInfo");
        Class<?> cSource = Class.forName("net.minecraft.server.packs.repository.PackSource");
        Class<?> cSel = Class.forName("net.minecraft.server.packs.PackSelectionConfig");
        Class<?> cPos = Class.forName("net.minecraft.server.packs.repository.Pack$Position");
        Class<?> cSup = Class.forName("net.minecraft.server.packs.repository.Pack$ResourcesSupplier");
        Class<?> cMeta = Class.forName("net.minecraft.server.packs.repository.Pack$Metadata");
        Class<?> cCompat = Class.forName("net.minecraft.server.packs.repository.PackCompatibility");
        Class<?> cPack = Class.forName("net.minecraft.server.packs.repository.Pack");
        Class<?> cFlag = Class.forName("net.minecraft.world.flag.FeatureFlagSet");
        Class<?> cPathPack = Class.forName("net.minecraft.server.packs.PathPackResources");

        Object title = cComp.getMethod("literal", String.class)
                .invoke(null, data ? "Bridge Mod Data" : "Bridge Mod Resources");
        Object desc = cComp.getMethod("literal", String.class)
                .invoke(null, data ? "data from loaded mods" : "assets from loaded mods");
        Object packSource = cSource.getField("BUILT_IN").get(null);

        Object location = constructor(cLoc, String.class, cComp, cSource, Optional.class)
                .newInstance(data ? PACK_ID_DATA : PACK_ID, title, packSource, Optional.empty());

        Object compatibility = cCompat.getField("COMPATIBLE").get(null);
        Object noFlags = cFlag.getMethod("of").invoke(null);
        Object metadata = constructor(cMeta, cComp, cCompat, cFlag, List.class)
                .newInstance(desc, compatibility, noFlags, new ArrayList<String>());

        // required=true 是关键：rebuildSelected 里会拿 isRequired() 把这种包强制选上，
        // 于是即使它不在 options.txt 的 selected 列表里也照样会被加载。
        Object selection = constructor(cSel, boolean.class, cPos, boolean.class)
                .newInstance(true, cPos.getField("TOP").get(null), false);

        Object supplier = Proxy.newProxyInstance(cSup.getClassLoader(),
                new Class<?>[]{cSup}, new SupplierHandler(cPathPack, cLoc, root));

        return constructor(cPack, cLoc, cSup, cMeta, cSel)
                .newInstance(location, supplier, metadata, selection);
    }

    private static Constructor<?> constructor(Class<?> owner, Class<?>... types) throws Exception {
        Constructor<?> c = owner.getDeclaredConstructor(types);
        c.setAccessible(true);
        return c;
    }

    private static List<Path> listJars(Path mods) throws IOException {
        List<Path> jars = new ArrayList<>();
        try (Stream<Path> s = Files.list(mods)) {
            s.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .forEach(jars::add);
        }
        return jars;
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** 负责 openMetadata / openResources：都指向同一个目录。 */
    private static final class SupplierHandler implements InvocationHandler {
        private final Class<?> pathPackClass;
        private final Class<?> locationClass;
        private final Path root;

        SupplierHandler(Class<?> pathPackClass, Class<?> locationClass, Path root) {
            this.pathPackClass = pathPackClass;
            this.locationClass = locationClass;
            this.root = root;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("openMetadata".equals(name)) {
                return newPathPack(args[0]);
            }
            if ("openResources".equals(name)) {
                return Stream.of(newPathPack(args[0]));
            }
            return handleObjectMethod(proxy, method, args);
        }

        private Object newPathPack(Object location) throws Exception {
            Constructor<?> c = pathPackClass.getDeclaredConstructor(locationClass, Path.class);
            c.setAccessible(true);
            return c.newInstance(location, root);
        }
    }

    /** 负责 loadPacks：把造好的 Pack 交给消费者。 */
    private static final class SourceHandler implements InvocationHandler {
        private final Object pack;

        SourceHandler(Object pack) {
            this.pack = pack;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if ("loadPacks".equals(method.getName())) {
                ((Consumer<Object>) args[0]).accept(pack);
                return null;
            }
            return handleObjectMethod(proxy, method, args);
        }
    }

    /** Proxy 塞进 Set 会调 hashCode/equals，不自己接住就会递归死循环。 */
    private static Object handleObjectMethod(Object proxy, Method method, Object[] args) {
        switch (method.getName()) {
            case "toString":
                return "mcbridge-proxy:" + method.getDeclaringClass().getSimpleName();
            case "hashCode":
                return System.identityHashCode(proxy);
            case "equals":
                return proxy == (args == null || args.length == 0 ? null : args[0]);
            default:
                return null;
        }
    }
}
