package mcbridge.fmlprobe;

import java.util.List;
import java.util.Optional;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforgespi.language.IModInfo;

/**
 * FML 模块层探针。
 *
 * 模组最常读的三样东西：ModList.get().isLoaded(...) 判依赖在不在、
 * getMods() 列清单、getModContainerById(id).getModInfo().getVersion() 比版本。
 * 这段代码在 FMLCommonSetupEvent 里跑，此时 agent 已经登记完清单。
 */
@EventBusSubscriber(modid = "fmlprobe")
public final class FmlProbe {
    public FmlProbe() {
    }

    /** toml 里的 entrypoint，占位用。 */
    public static void onInitialize() {
        System.out.println("[fmlprobe] entrypoint");
    }

    @SubscribeEvent
    public static void onCommonSetup(FMLCommonSetupEvent event) {
        boolean ok = true;

        int size = ModList.get().size();
        System.out.println("[fmlprobe] ModList.size = " + size);
        ok &= size >= 3; // minecraft + neoforge + 至少一个模组

        boolean self = ModList.get().isLoaded("fmlprobe");
        boolean missing = ModList.get().isLoaded("mcbridge_no_such_mod");
        System.out.println("[fmlprobe] isLoaded(fmlprobe) = " + self
                + ", isLoaded(mcbridge_no_such_mod) = " + missing);
        ok &= self && !missing;

        Optional<? extends ModContainer> c = ModList.get().getModContainerById("fmlprobe");
        String id = null;
        String ver = null;
        if (c.isPresent()) {
            IModInfo info = c.get().getModInfo();
            id = info.getModId();
            ver = info.getVersion().toString();
        }
        System.out.println("[fmlprobe] container id = " + id + ", version = " + ver);
        ok &= "fmlprobe".equals(id) && "1.0.0".equals(ver);

        List<IModInfo> mods = ModList.get().getMods();
        boolean versionsOk = !mods.isEmpty();
        for (IModInfo m : mods) {
            if (m.getVersion() == null || m.getModId() == null) {
                versionsOk = false;
            }
        }
        System.out.println("[fmlprobe] getMods().size = " + mods.size()
                + ", every entry has id+version = " + versionsOk);
        ok &= versionsOk;

        boolean sameList = FMLLoader.getCurrent().getLoadingModList() == ModList.get();
        boolean prod = FMLLoader.isProduction();
        System.out.println("[fmlprobe] FMLLoader.getLoadingModList() == ModList.get() = " + sameList
                + ", isProduction = " + prod);
        ok &= sameList;

        System.out.println("[fmlprobe] result = " + (ok ? "PASS" : "FAIL"));
    }
}