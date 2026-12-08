package mcbridge.meta;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-wide Mixin config registry.  Adapters never create a second Mixin
 * service; they hand configs to the host's single registrar.
 */
public final class UnifiedMixinService {
    public interface Registrar {
        void register(String modId, String config, URLClassLoader loader, Path jar);
    }

    private record Pending(String modId, String config, URLClassLoader loader, Path jar) { }

    private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();
    private static final List<Pending> PENDING = new ArrayList<>();
    private static volatile Registrar registrar;

    private UnifiedMixinService() { }

    public static synchronized void install(Registrar r) {
        if (registrar != null && registrar != r) {
            throw new IllegalStateException("UnifiedMixinService already installed");
        }
        registrar = r;
    }

    public static synchronized int registerFabric(FabricBridge bridge) {
        int count = 0;
        for (Map.Entry<String, List<String>> entry : bridge.mixinConfigsByMod().entrySet()) {
            String modId = entry.getKey();
            Path jar = bridge.modPath(modId);
            for (String config : entry.getValue()) {
                String key = modId + "!" + config;
                if (!REGISTERED.add(key)) continue;
                PENDING.add(new Pending(modId, config, bridge.gameClassLoader(), jar));
                count++;
            }
        }
        return count;
    }

    public static synchronized int registerNeoForge(NeoForgeBridge bridge) {
        int count = 0;
        for (NeoForgeBridge.MixinConfig cfg : bridge.mixinConfigs()) {
            String key = cfg.modId() + "!" + cfg.config();
            if (!REGISTERED.add(key)) continue;
            PENDING.add(new Pending(cfg.modId(), cfg.config(), cfg.loader(), cfg.jar()));
            count++;
        }
        return count;
    }

    /**
     * The registrar is ModLoader.registerMixinConfig, which calls
     * MixinBridge.addConfiguration and therefore requires MixinBootstrap.init()
     * to have completed.  Adapters run before that, so configs are queued and
     * flushed by Agent.premain right after MixinBridge.prepare().
     */
    public static synchronized int flush() {
        if (registrar == null) throw new IllegalStateException("no Mixin registrar installed");
        int count = 0;
        for (Pending p : PENDING) {
            registrar.register(p.modId(), p.config(), p.loader(), p.jar());
            count++;
        }
        PENDING.clear();
        return count;
    }

    public static int registeredCount() {
        return REGISTERED.size();
    }
}
