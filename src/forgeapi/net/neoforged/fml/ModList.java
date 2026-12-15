package net.neoforged.fml;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.config.IConfigSpec;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.language.SimpleModInfo;

/**
 * 载入完成的模组清单。
 *
 * 真实 NeoForge 会在 FML 启动时把 ModFile/ModContainer 一辆车装进来；
 * ModWeft 没有模块层，改成在 mods 加载完之后由 agent 反射调用
 * {@link #install(String, String, String)} 逐个登记。
 */
public class ModList {
    /** 老代码会直接摸这个静态字段，保留。 */
    public static final ModContainer INSTANCE = new ModContainer(new SimpleModInfo("mcbridge", "ModWeft", "0.1.24"));

    private static final ModList MOD_LIST = new ModList();

    private final Map<String, ModContainer> containers = new LinkedHashMap<>();

    public static ModList get() {
        return MOD_LIST;
    }

    public static synchronized void clear() {
        MOD_LIST.containers.clear();
    }

    /** agent 侧登记入口。 */
    public static synchronized void install(String modId, String displayName, String version) {
        if (modId == null || modId.isEmpty()) {
            return;
        }
        MOD_LIST.containers.put(modId, new ModContainer(new SimpleModInfo(modId, displayName, version)));
    }

    public boolean isLoaded(String modId) {
        return containers.containsKey(modId);
    }

    public int size() {
        return containers.size();
    }

    public List<IModInfo> getMods() {
        List<IModInfo> out = new ArrayList<>();
        for (ModContainer c : containers.values()) {
            out.add(c.getModInfo());
        }
        return Collections.unmodifiableList(out);
    }

    public Optional<? extends ModContainer> getModContainerById(String modId) {
        return Optional.ofNullable(containers.get(modId));
    }

    public Optional<ModContainer> getModContainerByObject(Object mod) {
        return Optional.empty();
    }

    public List<ModContainer> getSortedMods() {
        List<ModContainer> out = new ArrayList<>(containers.values());
        out.sort((a, b) -> a.getModId().compareTo(b.getModId()));
        return out;
    }

    public void forEachModContainer(java.util.function.BiConsumer<String, ModContainer> consumer) {
        for (Map.Entry<String, ModContainer> e : containers.entrySet()) {
            consumer.accept(e.getKey(), e.getValue());
        }
    }

    public void forEachModInOrder(java.util.function.Consumer<ModContainer> consumer) {
        for (ModContainer c : getSortedMods()) {
            consumer.accept(c);
        }
    }

    public <T> java.util.stream.Stream<T> applyForEachModContainer(
            java.util.function.Function<ModContainer, T> function) {
        return getSortedMods().stream().map(function);
    }

    public List<?> getModFiles() {
        return Collections.emptyList();
    }

    public Object getModFileById(String modId) {
        return null;
    }
}