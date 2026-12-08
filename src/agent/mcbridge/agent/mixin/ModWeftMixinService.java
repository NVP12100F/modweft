package mcbridge.agent.mixin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

import mcbridge.agent.Agent;
import mcbridge.agent.ModLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IAdviceProvider;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IFeatureValidator;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;

/**
 * ModWeft 自己的 MixinService。
 *
 * 关键点不是“实现所有接口”，而是把 Mixin 的类查找重新接回 ModWeft 的
 * per-mod URLClassLoader：
 *   - 配置从拥有它的 mod jar 读；
 *   - mixin 处理类从拥有它的 mod loader 加载；
 *   - 目标类的字节码从当前正在被 transform 的 loader 读。
 */
public final class ModWeftMixinService extends MixinServiceAbstract
        implements IClassProvider, IClassBytecodeProvider, IClassTracker,
                   ITransformerProvider, IMixinAuditTrail {

    private static final ThreadLocal<Deque<ClassLoader>> CONTEXT =
            ThreadLocal.withInitial(ArrayDeque::new);

    private static final IContainerHandle CONTAINER = new IContainerHandle() {
        @Override
        public String getId() {
            return "modweft";
        }

        @Override
        public String getDescription() {
            return "ModWeft agent";
        }

        @Override
        public String getAttribute(String key) {
            return null;
        }

        @Override
        public Collection<IContainerHandle> getNestedContainers() {
            return Collections.emptyList();
        }
    };

    public ModWeftMixinService() {
        super();
    }

    public static void pushContextLoader(ClassLoader loader) {
        if (loader != null) {
            CONTEXT.get().push(loader);
        }
    }

    public static void popContextLoader() {
        Deque<ClassLoader> stack = CONTEXT.get();
        if (!stack.isEmpty()) {
            stack.pop();
        }
        if (stack.isEmpty()) {
            CONTEXT.remove();
        }
    }

    private static ClassLoader contextLoader() {
        Deque<ClassLoader> stack = CONTEXT.get();
        return stack.isEmpty() ? null : stack.peek();
    }

    public IMixinTransformer createTransformer() {
        IMixinTransformerFactory factory = getInternal(IMixinTransformerFactory.class);
        if (factory == null) {
            throw new IllegalStateException("MixinTransformer.Factory was not offered by MixinBootstrap");
        }
        return factory.createTransformer();
    }

    @Override
    public String getName() {
        return "ModWeft";
    }

    @Override
    public boolean isValid() {
        return true;
    }

    @Override
    public MixinEnvironment.Phase getInitialPhase() {
        return MixinEnvironment.Phase.INIT;
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMinCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_17;
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMaxCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_25;
    }

    @Override
    public IClassProvider getClassProvider() {
        return this;
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return this;
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return this;
    }

    @Override
    public IClassTracker getClassTracker() {
        return this;
    }

    @Override
    public IMixinAuditTrail getAuditTrail() {
        return this;
    }

    @Override
    public IFeatureValidator getFeatureValidator() {
        return IFeatureValidator.ALLOW_ALL;
    }

    @Override
    public IAdviceProvider getAdviceProvider() {
        return IAdviceProvider.GENERIC;
    }

    @Override
    public Collection<String> getPlatformAgents() {
        return Collections.emptyList();
    }

    @Override
    public IContainerHandle getPrimaryContainer() {
        return CONTAINER;
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        InputStream in = ModLoader.openMixinResource(name);
        if (in != null) {
            return in;
        }
        ClassLoader ctx = contextLoader();
        if (ctx != null) {
            in = ctx.getResourceAsStream(name);
            if (in != null) {
                return in;
            }
        }
        ClassLoader self = ModWeftMixinService.class.getClassLoader();
        if (self != null) {
            in = self.getResourceAsStream(name);
            if (in != null) {
                return in;
            }
        }
        return ClassLoader.getSystemResourceAsStream(name);
    }

    // ---- IClassProvider ----

    @Override
    public URL[] getClassPath() {
        List<URL> urls = ModLoader.mixinClassPath();
        return urls.toArray(new URL[0]);
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        return findClass(name, false);
    }

    @Override
    public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
        boolean debug = name.contains("GlobalAttachmentsImpl") || name.contains("chunk.RenderSection");
        URLClassLoader owner = ModLoader.mixinClassLoader(name);
        if (debug) {
            System.out.println("[meta][findClass] " + name + " owner=" + owner
                    + " ctx=" + contextLoader() + " loaders=" + ModLoader.mixinLoaders().size());
        }
        if (owner != null) {
            return Class.forName(name, initialize, owner);
        }
        ClassLoader ctx = contextLoader();
        if (ctx != null) {
            try {
                return Class.forName(name, initialize, ctx);
            } catch (ClassNotFoundException ignored) {
            }
        }
        for (URLClassLoader loader : ModLoader.mixinLoaders()) {
            try {
                return Class.forName(name, initialize, loader);
            } catch (ClassNotFoundException ignored) {
                if (debug) System.out.println("[meta][findClass]   miss " + loader);
            }
        }
        return Class.forName(name, initialize, ModWeftMixinService.class.getClassLoader());
    }

    @Override
    public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, ModWeftMixinService.class.getClassLoader());
    }

    // ---- IClassBytecodeProvider ----

    @Override
    public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
        return getClassNode(name, false, 0);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers)
            throws ClassNotFoundException, IOException {
        return getClassNode(name, runTransformers, 0);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags)
            throws ClassNotFoundException, IOException {
        byte[] bytes = ModLoader.mixinClassBytes(name);
        if (bytes == null) {
            String path = name.replace('.', '/') + ".class";
            ClassLoader ctx = contextLoader();
            if (ctx != null) {
                try (InputStream in = ctx.getResourceAsStream(path)) {
                    if (in != null) {
                        bytes = in.readAllBytes();
                    }
                }
            }
            if (bytes == null) {
                try (InputStream in = ClassLoader.getSystemResourceAsStream(path)) {
                    if (in != null) {
                        bytes = in.readAllBytes();
                    }
                }
            }
            if (bytes == null) {
                for (URLClassLoader loader : ModLoader.mixinLoaders()) {
                    try (InputStream in = loader.getResourceAsStream(path)) {
                        if (in != null) {
                            bytes = in.readAllBytes();
                            break;
                        }
                    }
                }
            }
        }
        if (bytes == null) {
            throw new ClassNotFoundException(name);
        }
        ClassReader reader = new ClassReader(bytes);
        ClassNode node = new ClassNode();
        reader.accept(node, readerFlags);
        return node;
    }

    // ---- IClassTracker ----

    @Override
    public void registerInvalidClass(String className) {
        // Mixin 在准备阶段会把尚未加载的 mixin 类登记为 invalid；这不影响
        // 后续 apply，真正的注入结果以 apply / InjectionError 日志为准。
    }

    @Override
    public boolean isClassLoaded(String className) {
        // Mixin 处理类是由 MixinService 自己按需加载的，不应被当成“目标类已加载”。
        // 否则每个 @Mixin 在 init 阶段都会被标记 invalid，后续只拷贝方法、
        // 不处理 @Inject/@Redirect，表现为“apply 成功但注入不生效”。
        String dotted = className.replace('/', '.');
        if (ModLoader.isMixinClass(dotted)) {
            return false;
        }
        return Agent.isClassLoaded(dotted);
    }

    @Override
    public String getClassRestrictions(String className) {
        // Mixin 会对返回值直接调用 length()；返回 null 会在 apply 阶段 NPE。
        return "";
    }

    // ---- ITransformerProvider ----

    @Override
    public Collection<ITransformer> getTransformers() {
        return Collections.emptyList();
    }

    @Override
    public Collection<ITransformer> getDelegatedTransformers() {
        return Collections.emptyList();
    }

    @Override
    public void addTransformerExclusion(String name) {
        // no-op: ModWeft 自己决定哪些类跳过
    }

    // ---- IMixinAuditTrail ----

    @Override
    public void onApply(String configName, String mixinName) {
        System.out.println("[mixin] apply " + mixinName + " from " + configName);
    }

    @Override
    public void onPostProcess(String className) {
    }

    @Override
    public void onGenerate(String className, String mixinName) {
        System.out.println("[mixin] generate " + className + " from " + mixinName);
    }
}
