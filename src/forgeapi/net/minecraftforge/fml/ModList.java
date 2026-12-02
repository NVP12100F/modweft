package net.minecraftforge.fml;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 最小 ModList：平台 Mod 用它询问依赖是否存在。 */
public final class ModList {
    private static final ModList INSTANCE = new ModList();

    private ModList() {
    }

    public static ModList get() {
        return INSTANCE;
    }

    public static boolean isLoaded(String modId) {
        String clean = modId == null ? "" : modId.replace("\"", "").trim();
        // forge / minecraft / neoforge 是平台自身，视为已加载。
        return "forge".equals(clean) || "neoforge".equals(clean)
                || "minecraft".equals(clean) || "mcbridge".equals(clean);
    }

    public static Optional<ModContainer> getModContainerById(String modId) {
        return Optional.of(ModContainer.INSTANCE);
    }

    public static List<ModContainer> getMods() {
        return new ArrayList<>();
    }
}
