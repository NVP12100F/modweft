package net.fabricmc.loader.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;

/**
 * 桩：真 Fabric 的这个类型是 <b>interface</b>，不是 class。
 *
 * 这一点很关键：模组 jar 里 {@code FabricLoader.getInstance()} 的常量池项是
 * {@code InterfaceMethodref}。如果我们提供一个 class，JVM 会直接抛
 * {@code IncompatibleClassChangeError: ... must be Methodref constant}。
 *
 * 所以这里保持 interface 形状，具体实现放在嵌套的 Impl 里。
 */
public interface FabricLoader {

    static FabricLoader getInstance() {
        return Impl.INSTANCE;
    }

    /** 这个 modid 有没有被加载。 */
    boolean isModLoaded(String modId);

    /** 已加载的模组数量。真 Fabric 返回 ModContainer 列表，这里只给数量。 */
    int getModCount();

    /** 游戏目录下的 config 目录。真 Fabric 返回绝对路径，这里问 Bridge 要。 */
    java.nio.file.Path getConfigDir();

    /** 游戏根目录；Sodium 的指纹代码要读它。 */
    java.nio.file.Path getGameDir();

    /**
     * 真 Fabric 按 modid 查容器。Sodium 的客户端入口会拿它读版本号；
     * 未加载时必须是 Optional.empty，而不是抛异常。
     */
    Optional<ModContainer> getModContainer(String modId);

    /** 真 Fabric 的公开入口查询；没有监听器时返回空列表。 */
    <T> List<T> getEntrypoints(String key, Class<T> type);

    /** 带 provider 的入口查询；Sodium 的 config API 用它遍历 ConfigEntryPoint。 */
    <T> List<EntrypointContainer<T>> getEntrypointContainers(String key, Class<T> type);

    /** Sodium 用这个决定是否显示调试选项；非开发环境返回 false。 */
    boolean isDevelopmentEnvironment();

    /**
     * 客户端/服务端环境。Twilight Forest Re26 的入口用它选择 client 分支；
     * 当前测试进程是客户端，固定返回 CLIENT。真 Fabric 里这是接口方法，
     * 这里用 default 实现，保持接口形状不变。
     */
    default EnvType getEnvironmentType() {
        return EnvType.CLIENT;
    }

    Collection<ModContainer> getAllMods();

    final class Impl implements FabricLoader {

        private static final Impl INSTANCE = new Impl();

        private Impl() {}

        @Override
        public boolean isModLoaded(String modId) {
            return Boolean.TRUE.equals(
                    call("isModLoaded", new Class<?>[]{String.class}, new Object[]{modId}));
        }

        @Override
        public int getModCount() {
            Object r = call("modCount", new Class<?>[0], new Object[0]);
            return r instanceof Integer ? (Integer) r : 0;
        }

        @Override
        public java.nio.file.Path getConfigDir() {
            Object r = call("configDir", new Class<?>[0], new Object[0]);
            return r instanceof java.nio.file.Path
                    ? (java.nio.file.Path) r
                    : java.nio.file.Path.of("config");
        }

        @Override
        public java.nio.file.Path getGameDir() {
            Object r = call("gameDir", new Class<?>[0], new Object[0]);
            return r instanceof java.nio.file.Path
                    ? (java.nio.file.Path) r
                    : java.nio.file.Path.of(".");
        }

        @Override
        public Optional<ModContainer> getModContainer(String modId) {
            Object version = call("modVersion", new Class<?>[]{String.class}, new Object[]{modId});
            if (version == null) {
                return Optional.empty();
            }
            return Optional.of(new SimpleModContainer(modId, String.valueOf(version)));
        }

        @Override
        public <T> List<T> getEntrypoints(String key, Class<T> type) {
            List<EntrypointContainer<T>> containers = getEntrypointContainers(key, type);
            java.util.List<T> out = new java.util.ArrayList<>();
            for (EntrypointContainer<T> container : containers) {
                out.add(container.getEntrypoint());
            }
            return out;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<EntrypointContainer<T>> getEntrypointContainers(String key, Class<T> type) {
            Object raw = call("entrypointObjects",
                    new Class<?>[]{String.class, String.class},
                    new Object[]{key, type == null ? "" : type.getName()});
            if (!(raw instanceof List<?>)) {
                return List.of();
            }
            java.util.List<EntrypointContainer<T>> out = new java.util.ArrayList<>();
            for (Object rowObject : (List<?>) raw) {
                if (!(rowObject instanceof Object[]) || ((Object[]) rowObject).length < 3) {
                    continue;
                }
                Object[] row = (Object[]) rowObject;
                final T entrypoint;
                try {
                    entrypoint = type == null ? (T) row[2] : type.cast(row[2]);
                } catch (Throwable mismatch) {
                    continue;
                }
                final String modId = String.valueOf(row[0]);
                final String version = String.valueOf(row[1]);
                out.add(new EntrypointContainer<T>() {
                    @Override
                    public T getEntrypoint() {
                        return entrypoint;
                    }

                    @Override
                    public ModContainer getProvider() {
                        return new SimpleModContainer(modId, version);
                    }
                });
            }
            return out;
        }

        @Override
        public boolean isDevelopmentEnvironment() {
            return false;
        }

        @Override
        public Collection<ModContainer> getAllMods() {
            Object raw = call("mods", new Class<?>[0], new Object[0]);
            if (!(raw instanceof java.util.Collection<?>)) {
                return List.of();
            }
            java.util.List<ModContainer> out = new java.util.ArrayList<>();
            for (Object row : (java.util.Collection<?>) raw) {
                if (row instanceof String[] && ((String[]) row).length >= 3) {
                    String[] parts = (String[]) row;
                    out.add(new SimpleModContainer(parts[1], parts[2]));
                }
            }
            return out;
        }

        private static Object call(String name, Class<?>[] types, Object[] args) {
            // 桩在 bootstrap、Bridge 在 app，所以先从自己这边试，不行再问 system。
            for (ClassLoader l : new ClassLoader[]{
                    Impl.class.getClassLoader(), ClassLoader.getSystemClassLoader()}) {
                try {
                    Class<?> c = Class.forName("mcbridge.agent.Bridge", true, l);
                    return c.getMethod(name, types).invoke(null, args);
                } catch (Throwable ignored) {
                    // 试下一个
                }
            }
            System.out.println("[stub] FabricLoader." + name + " unavailable");
            return null;
        }
    }

    /** 最小 ModContainer：只有 Sodium 这类入口需要的 id / version。 */
    final class SimpleModContainer implements ModContainer {
        private final String id;
        private final ModMetadata metadata;

        SimpleModContainer(String id, String version) {
            this.id = id;
            this.metadata = new SimpleMetadata(id, version);
        }

        @Override
        public ModMetadata getMetadata() {
            return metadata;
        }

        @Override
        public String toString() {
            return id;
        }
    }

    final class SimpleMetadata implements ModMetadata {
        private final String id;
        private final String name;
        private final Version version;

        SimpleMetadata(String id, String version) {
            this.id = id;
            this.name = "sodium".equals(id) ? "Sodium" : id;
            this.version = new SimpleVersion(version);
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Version getVersion() {
            return version;
        }

        @Override
        public java.util.Optional<String> getIconPath(int size) {
            // ModMenu 的 FabricIconHandler 用 getRootPaths().get(0) 解析这个相对路径。
            // Agent 会把 ModMenu 的 unknown_icon.png 放到 <game>/mcbridge-icons/。
            return java.util.Optional.of("mcbridge-icons/unknown.png");
        }
    }

    final class SimpleVersion implements Version {
        private final String value;

        SimpleVersion(String value) {
            this.value = value;
        }

        @Override
        public String getFriendlyString() {
            return value;
        }

        @Override
        public int compareTo(Version other) {
            try {
                return SemanticVersion.parse(value).compareTo(other);
            } catch (VersionParsingException e) {
                return value.compareTo(other.getFriendlyString());
            }
        }

        @Override
        public String toString() {
            return value;
        }
    }
}
