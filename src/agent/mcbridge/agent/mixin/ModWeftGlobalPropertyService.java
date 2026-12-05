package mcbridge.agent.mixin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IPropertyKey;

/**
 * Mixin 的全局属性表。Sponge 自带的两个实现分别依赖 LaunchWrapper 和
 * ModLauncher；ModWeft 两者都没有，直接给一个线程安全的 Map 实现即可。
 */
public final class ModWeftGlobalPropertyService implements IGlobalPropertyService {

    private final Map<String, Object> values = new ConcurrentHashMap<>();

    private static final class Key implements IPropertyKey {
        private final String name;

        Key(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    @Override
    public IPropertyKey resolveKey(String name) {
        return new Key(name);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getProperty(IPropertyKey key) {
        return key == null ? null : (T) values.get(key.toString());
    }

    @Override
    public void setProperty(IPropertyKey key, Object value) {
        if (key != null) {
            values.put(key.toString(), value);
        }
    }

    @Override
    public <T> T getProperty(IPropertyKey key, T defaultValue) {
        T value = getProperty(key);
        return value == null ? defaultValue : value;
    }

    @Override
    public String getPropertyString(IPropertyKey key, String defaultValue) {
        Object value = getProperty(key);
        return value == null ? defaultValue : String.valueOf(value);
    }
}
