package mcbridge.agent;

import java.util.ArrayList;
import java.util.List;

/** 被注入进 Minecraft 的指令最终调到这里。只用英文，免得日志编码出问题。 */
public final class Hook {
    /** 这些 hook 只有 Fabric API 在场才有意义；纯 NeoForge 模式直接走原版路径。 */
    private static boolean hasFabricClass(String resource) {
        return ClassLoader.getSystemResource(resource) != null
                || Hook.class.getClassLoader() != null
                && Hook.class.getClassLoader().getResource(resource) != null;
    }

    /** Fabric entrypoint lifecycle hook, injected at the tail of Minecraft.<init>. */
    public static void metaClientConstructed(Object minecraft) {
        MetaHost.onClientConstructed(minecraft);
    }

    /**
     * Injected at the entry of DebugScreenEntryList.&lt;init&gt;, which runs
     * after Minecraft.options is assigned and before the GPU window exists.
     */
    public static void metaClientConstructed() {
        try {
            Class<?> minecraft = Class.forName("net.minecraft.client.Minecraft");
            Object instance = minecraft.getMethod("getInstance").invoke(null);
            if (instance != null) MetaHost.onClientConstructed(instance);
        } catch (Throwable t) {
            System.out.println("[meta][fabric] client entrypoint hook failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static boolean viewAreaRepairLogged;
    private static int sodiumFrameCounter;
    private static boolean sodiumSawBuildQueueNonEmpty;
    private static boolean sodiumPlayerLoadedSignaled;
    private static boolean sodiumLoadingDismissed;
    private static final java.util.Set<Long> sodiumSeededChunks = new java.util.HashSet<>();
    private static final java.util.Set<Long> sodiumDataChunks = new java.util.HashSet<>();
    private static int unpackLogCount;

    /**
     * Fabric AttachmentTarget 的最小存储。Fabric API 的 AttachmentTargetsMixin
     * 是多目标方法 mixin，mcbridge 目前只合并注解注入、不合并新增方法；
     * Entity 上因此没有 getAttached/setAttached。这里给 Entity 补桥，
     * 用弱引用实体键 + IdentityHashMap 保存 AttachmentType -> value。
     */
    private static final java.util.Map<Object, java.util.IdentityHashMap<Object, Object>> ATTACHMENTS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final java.util.Set<Object> MODMENU_TITLE_BUTTONS =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /**
     * Fabric Rendering API 的 EntityRenderState 扩展数据。
     * 26.3 的 fabric-rendering-v1 通过多目标 RenderStateMixin 注入 setData；
     * 若该 mixin 因目标类加载顺序没有生效，TACZ 的 NativeMuzzleEffects 会
     * 直接 NoSuchMethodError。这里给 EntityRenderState 补一套等价的桥，
     * 用弱引用状态对象 + IdentityHashMap 保存 RenderStateDataKey 值。
     */
    private static final java.util.Map<Object, java.util.IdentityHashMap<Object, Object>> RENDER_STATE_DATA =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Fabric 的 ClientTooltipComponentCallback。原版 ClientTooltipComponent.create
     * 只认 BundleTooltip / ActivePlayersTooltip；TACZ 的 GunTooltip 必须由这个回调
     * 转成 ClientGunTooltip。fabric-rendering-v1 的 mixin 在某些加载顺序下没有织入，
     * 这里直接在 create 头部问一次回调，拿到就返回，拿不到再走原版 switch。
     */
    private static Object tooltipInvoker;
    private static java.lang.reflect.Method tooltipGetClient;
    private static boolean tooltipProbeFailed;

    public static Object createClientTooltip(Object component) {
        try {
            if (tooltipInvoker == null && !tooltipProbeFailed) {
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                Class<?> callback = Class.forName(
                        "net.fabricmc.fabric.api.client.rendering.v1.ClientTooltipComponentCallback",
                        true, cl == null ? Hook.class.getClassLoader() : cl);
                Object event = callback.getField("EVENT").get(null);
                tooltipInvoker = event.getClass().getMethod("invoker").invoke(event);
                Class<?> tooltip = Class.forName(
                        "net.minecraft.world.inventory.tooltip.TooltipComponent",
                        true, cl == null ? Hook.class.getClassLoader() : cl);
                tooltipGetClient = callback.getMethod("getClientComponent", tooltip);
            }
            if (tooltipInvoker == null || tooltipGetClient == null) {
                return null;
            }
            return tooltipGetClient.invoke(tooltipInvoker, component);
        } catch (Throwable t) {
            if (!tooltipProbeFailed) {
                tooltipProbeFailed = true;
                System.out.println("[agent] tooltip callback probe failed: " + t);
            }
            return null;
        }
    }

    /**
     * TACZ 的 gun pack 资源不是普通资源包：它把 display/geo/texture 放在
     * versions/&lt;ver&gt;/tacz/&lt;pack&gt;/assets 下，靠 Fabric ResourceLoader
     * 的 reload listener 填 ClientAssetsManager。当前 host 的 Fabric mixin
     * 没有织入 SimpleReloadInstanceMixin，listener 注册了但永远不会被调用，
     * 于是 ClientIndexManager 只能看到 index，看不到 display，物品图标回退
     * 成 missing texture。这里在 ClientIndexManager.reload() 头部手动跑一遍
     * TACZ 自己注册的 listener：prepare(ResourceManager) + apply(...)。
     * 只跑一次；gunDisplay 已经能查到就直接返回。
     */
    private static volatile boolean taczAssetsReady;

    public static void reloadTaczAssets() {
        if (taczAssetsReady) {
            return;
        }
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = Hook.class.getClassLoader();
        }
        try {
            Class<?> camClass = Class.forName(
                    "com.tacz.guns.client.resource.ClientAssetsManager", true, cl);
            Object cam = camClass.getField("INSTANCE").get(null);
            Class<?> idClass = Class.forName("net.minecraft.resources.Identifier", true, cl);
            Object probe = idClass.getMethod("parse", String.class)
                    .invoke(null, "tacz:glock_17_display");
            Object before = camClass.getMethod("getGunDisplay", idClass).invoke(cam, probe);
            if (before != null) {
                taczAssetsReady = true;
                return;
            }

            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", true, cl);
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            Object rm = mcClass.getMethod("getResourceManager").invoke(mc);
            Class<?> rmClass = Class.forName(
                    "net.minecraft.server.packs.resources.ResourceManager", true, cl);
            Class<?> pfClass = Class.forName(
                    "net.minecraft.util.profiling.ProfilerFiller", true, cl);
            Object profiler = Class.forName(
                    "net.minecraft.util.profiling.InactiveProfiler", true, cl)
                    .getField("INSTANCE").get(null);

            Object displayId = idClass.getMethod("parse", String.class)
                    .invoke(null, "tacz:display/guns/glock_17_display.json");
            java.util.List<?> stack = (java.util.List<?>) rmClass
                    .getMethod("getResourceStack", idClass).invoke(rm, displayId);
            System.out.println("[tacz] display resource stack=" + (stack == null ? -1 : stack.size()));

            java.lang.reflect.Field f = camClass.getDeclaredField("listeners");
            f.setAccessible(true);
            java.util.List<?> listeners = (java.util.List<?>) f.get(cam);
            if (listeners == null || listeners.isEmpty()) {
                System.out.println("[tacz] no client asset listeners registered");
                return;
            }

            int ok = 0;
            int skip = 0;
            int fail = 0;
            for (Object listener : listeners) {
                String simple = listener.getClass().getSimpleName();
                if (simple.contains("GltfManager") || simple.contains("ClientAssetsManager$")) {
                    skip++;
                    continue;
                }
                java.lang.reflect.Method prepare = findListenerMethod(listener.getClass(), "prepare", 2);
                java.lang.reflect.Method apply = findListenerMethod(listener.getClass(), "apply", 3);
                if (prepare == null || apply == null) {
                    skip++;
                    continue;
                }
                try {
                    Object prepared = prepare.invoke(listener, rm, profiler);
                    apply.invoke(listener, prepared, rm, profiler);
                    ok++;
                } catch (Throwable t) {
                    fail++;
                    Throwable root = t;
                    while (root.getCause() != null && root.getCause() != root) {
                        root = root.getCause();
                    }
                    System.out.println("[tacz] reload " + simple + " failed: " + root);
                }
            }

            Object after = camClass.getMethod("getGunDisplay", idClass).invoke(cam, probe);
            taczAssetsReady = after != null;
            System.out.println("[tacz] client assets reload ok=" + ok + " skip=" + skip
                    + " fail=" + fail + " gunDisplay=" + (after != null));
            debugTaczGunModels(cl, mc, idClass);
        } catch (Throwable t) {
            System.out.println("[tacz] client assets reload failed: " + t);
        }
    }

    /** 诊断：打印快捷栏里每把枪的 display/common index/3D model 状态。 */
    private static void debugTaczGunModels(ClassLoader cl, Object mc, Class<?> idClass) {
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", true, cl);
            Object player = mcClass.getField("player").get(mc);
            if (player == null) {
                System.out.println("[tacz] model probe: no player");
                return;
            }
            Object inv = player.getClass().getMethod("getInventory").invoke(player);
            Class<?> stackClass = Class.forName("net.minecraft.world.item.ItemStack", true, cl);
            Class<?> igunClass = Class.forName("com.tacz.guns.api.item.IGun", true, cl);
            Class<?> apiClass = Class.forName("com.tacz.guns.api.TimelessAPI", true, cl);
            java.lang.reflect.Method getItem = null;
            for (java.lang.reflect.Method m : inv.getClass().getMethods()) {
                if (m.getName().equals("getItem") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == int.class) {
                    getItem = m;
                    break;
                }
            }
            if (getItem == null) {
                System.out.println("[tacz] model probe: no Inventory.getItem");
                return;
            }
            java.lang.reflect.Method getGunId = igunClass.getMethod("getGunId", stackClass);
            java.lang.reflect.Method getDisplayId = igunClass.getMethod("getGunDisplayId", stackClass);
            java.lang.reflect.Method getCommon = apiClass.getMethod("getCommonGunIndex", idClass);
            java.lang.reflect.Method getDisplay = apiClass.getMethod("getGunDisplay", stackClass);
            for (int i = 0; i < 9; i++) {
                Object stack = getItem.invoke(inv, i);
                if (stack == null || Boolean.TRUE.equals(stackClass.getMethod("isEmpty").invoke(stack))) {
                    continue;
                }
                Object item = stackClass.getMethod("getItem").invoke(stack);
                if (!igunClass.isInstance(item)) {
                    continue;
                }
                Object gunId = getGunId.invoke(item, stack);
                Object displayId = getDisplayId.invoke(item, stack);
                Object common = getCommon.invoke(null, gunId);
                boolean hasCommon = common instanceof java.util.Optional<?>
                        && ((java.util.Optional<?>) common).isPresent();
                Object display = getDisplay.invoke(null, stack);
                String model = "no-display";
                if (display instanceof java.util.Optional<?> opt && opt.isPresent()) {
                    Object inst = opt.get();
                    Object gm = inst.getClass().getMethod("getGunModel").invoke(inst);
                    model = gm == null ? "null" : gm.getClass().getSimpleName();
                }
                System.out.println("[tacz] slot " + i + " gun=" + gunId
                        + " displayId=" + displayId + " common=" + hasCommon + " model=" + model);
            }
        } catch (Throwable t) {
            System.out.println("[tacz] model probe failed: " + t);
        }
    }

    private static java.lang.reflect.Method findListenerMethod(Class<?> type, String name, int params) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == params && !m.isBridge()) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        return null;
    }

    public static void renderStateSetData(Object state, Object key, Object value) {
        synchronized (RENDER_STATE_DATA) {
            java.util.IdentityHashMap<Object, Object> map = RENDER_STATE_DATA.get(state);
            if (map == null) {
                if (value == null) {
                    return;
                }
                map = new java.util.IdentityHashMap<>();
                RENDER_STATE_DATA.put(state, map);
            }
            if (value == null) {
                map.remove(key);
            } else {
                map.put(key, value);
            }
        }
    }

    public static Object renderStateGetData(Object state, Object key) {
        synchronized (RENDER_STATE_DATA) {
            java.util.IdentityHashMap<Object, Object> map = RENDER_STATE_DATA.get(state);
            return map == null ? null : map.get(key);
        }
    }

    public static Object renderStateGetDataOrDefault(Object state, Object key, Object fallback) {
        synchronized (RENDER_STATE_DATA) {
            java.util.IdentityHashMap<Object, Object> map = RENDER_STATE_DATA.get(state);
            Object value = map == null ? null : map.get(key);
            return value == null ? fallback : value;
        }
    }

    public static void renderStateClearData(Object state) {
        synchronized (RENDER_STATE_DATA) {
            RENDER_STATE_DATA.remove(state);
        }
    }

    /** Fabric Creative Tab API 的分页字段；CreativeModeTabMixin 未生效时用它补桥。 */
    private static final java.util.Map<Object, Integer> TAB_PAGES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    public static int renderTabGetPage(Object tab) {
        Integer page = TAB_PAGES.get(tab);
        return page == null ? 0 : page;
    }

    public static void renderTabSetPage(Object tab, int page) {
        TAB_PAGES.put(tab, page);
    }

    public static Object getAttached(Object target, Object type) {
        synchronized (ATTACHMENTS) {
            java.util.IdentityHashMap<Object, Object> map = ATTACHMENTS.get(target);
            return map == null ? null : map.get(type);
        }
    }

    public static Object setAttached(Object target, Object type, Object value) {
        synchronized (ATTACHMENTS) {
            java.util.IdentityHashMap<Object, Object> map = ATTACHMENTS.get(target);
            if (map == null) {
                if (value == null) {
                    return null;
                }
                map = new java.util.IdentityHashMap<>();
                ATTACHMENTS.put(target, map);
            }
            if (value == null) {
                return map.remove(type);
            }
            return map.put(type, value);
        }
    }

    public static boolean hasAttached(Object target, Object type) {
        return getAttached(target, type) != null;
    }

    /**
     * 实体存档：把这张实体身上的 attachment 交给 Fabric 自己的序列化器。
     * 只有 AttachmentType 声明了 persistent 的才写，判定和写盘都在
     * AttachmentSerializingImpl 里，我们不重复实现 codec 逻辑。
     */
    public static void captureAttachments(String marker, Object entity, Object output) {
        java.util.IdentityHashMap<Object, Object> map;
        synchronized (ATTACHMENTS) {
            map = ATTACHMENTS.get(entity);
        }
        if (map == null || map.isEmpty()) {
            return;
        }
        try {
            Class<?> impl = Class.forName("net.fabricmc.fabric.impl.attachment.AttachmentSerializingImpl");
            Class<?> outClass = Class.forName("net.minecraft.world.level.storage.ValueOutput");
            java.lang.reflect.Method has = impl.getMethod("hasPersistentAttachments",
                    java.util.IdentityHashMap.class);
            if (!Boolean.TRUE.equals(has.invoke(null, map))) {
                return;
            }
            java.lang.reflect.Method serialize = impl.getMethod("serializeAttachmentData",
                    outClass, java.util.IdentityHashMap.class);
            serialize.invoke(null, output, map);
        } catch (ClassNotFoundException e) {
            // 没装 fabric-api，实体上也不会有 persistent attachment。
        } catch (Throwable t) {
            System.out.println("[hook] attachment save failed: " + t);
        }
    }

    /** 实体读档：把 Fabric 反序列化出来的表直接换上去。 */
    public static void restoreAttachments(String marker, Object entity, Object input) {
        try {
            Class<?> impl = Class.forName("net.fabricmc.fabric.impl.attachment.AttachmentSerializingImpl");
            Class<?> inClass = Class.forName("net.minecraft.world.level.storage.ValueInput");
            java.lang.reflect.Method deserialize = impl.getMethod("deserializeAttachmentData", inClass);
            Object loaded = deserialize.invoke(null, input);
            if (loaded instanceof java.util.IdentityHashMap<?, ?> lm && !lm.isEmpty()) {
                @SuppressWarnings("unchecked")
                java.util.IdentityHashMap<Object, Object> cast = (java.util.IdentityHashMap<Object, Object>) lm;
                synchronized (ATTACHMENTS) {
                    ATTACHMENTS.put(entity, cast);
                }
            }
        } catch (ClassNotFoundException e) {
            // 同上。
        } catch (Throwable t) {
            System.out.println("[hook] attachment load failed: " + t);
        }
    }

    /**
     * TF 首次穿门的主要耗时在 loadSurroundingArea 里串行加载 5x5 个区块。
     * 这里缩成 1x1：只加载目标区块本身；找不到安全落点时 TF 自己的
     * findPortalCoords 仍会走 fallback。
     */
    public static void loadTfSurroundingArea(Object level, Object vec) {
        long t0 = System.nanoTime();
        try {
            Class<?> vecClass = vec.getClass();
            double x = vecClass.getField("x").getDouble(vec);
            double z = vecClass.getField("z").getDouble(vec);
            int cx = ((int) Math.floor(x)) >> 4;
            int cz = ((int) Math.floor(z)) >> 4;
            java.lang.reflect.Method getChunk = level.getClass().getMethod(
                    "getChunk", int.class, int.class);
            for (int dx = 0; dx <= 0; dx++) {
                for (int dz = 0; dz <= 0; dz++) {
                    getChunk.invoke(level, cx + dx, cz + dz);
                }
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            System.out.println("[agent] TFTeleporter surrounding area 1x1 preloaded at " + cx + "," + cz
                    + " in " + ms + " ms");
        } catch (Throwable t) {
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            System.out.println("[agent] TFTeleporter 1x1 preload failed after " + ms + " ms: " + t);
        }
    }

    /** 纯测试：把SECTION剔除面放宽到 ±10000 格，用来判断黑块是剔除错了还是 section 没建。 */
    private static Object makeHugeFrustum(Object projection, Object modelView,
                                          double px, double py, double pz) throws Exception {
        Class<?> matrix4fc = Class.forName("org.joml.Matrix4fc");
        Class<?> matrix4f = Class.forName("org.joml.Matrix4f");
        Class<?> frustumClass = Class.forName("net.minecraft.client.renderer.culling.Frustum");
        Object frustum = frustumClass.getConstructor(matrix4fc, matrix4f)
                .newInstance(projection, modelView);
        Object huge = matrix4f.getConstructor().newInstance();
        matrix4f.getMethod("setOrtho",
                        float.class, float.class, float.class, float.class, float.class, float.class)
                .invoke(huge, -10000.0f, 10000.0f, -10000.0f, 10000.0f, -10000.0f, 10000.0f);
        Class<?> intersectionClass = Class.forName("org.joml.FrustumIntersection");
        Object intersection = intersectionClass.getConstructor(matrix4fc).newInstance(huge);
        java.lang.reflect.Field field = frustumClass.getDeclaredField("intersection");
        field.setAccessible(true);
        field.set(frustum, intersection);
        frustumClass.getMethod("prepare", double.class, double.class, double.class)
                .invoke(frustum, px, py, pz);
        return frustum;
    }

    private static String playerLoadState(Object connection) {
        try {
            java.lang.reflect.Field trackerField =
                    connection.getClass().getDeclaredField("levelLoadTracker");
            trackerField.setAccessible(true);
            Object tracker = trackerField.get(connection);
            if (tracker == null) return "null-tracker";
            java.lang.reflect.Field stateField =
                    tracker.getClass().getDeclaredField("clientState");
            stateField.setAccessible(true);
            Object state = stateField.get(tracker);
            return state == null ? "null-state" : state.getClass().getSimpleName();
        } catch (Throwable t) {
            return "unknown:" + t;
        }
    }
    private static boolean viewAreaFailureLogged;
    private static boolean sodiumRendererReloaded;

    private static final int LOG_LIMIT = 8;
    /** 同一 marker 的 [injected] 日志上限；Sodium 的每帧钩子会把日志刷到 GB 级。 */
    private static final java.util.Map<String, Integer> LOG_COUNTS =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Integer> HOLDER_LOGS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private Hook() {}

    private static final String TITLE_WATERMARK =
            "已修改 / ModWeft v" + Version.MODWEFT_VERSION;

    /**
     * 主菜单右下角的运行时水印。用 StringWidget 而不是改渲染管线，
     * 这样不依赖 26.3 的 GuiGraphicsExtractor 签名，也不会挡住按钮。
     */
    private static void addVersionWatermark() {
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                return;
            }
            Object gui = mcClass.getField("gui").get(mc);
            Class<?> screenClass = Class.forName("net.minecraft.client.gui.screens.Screen");
            Object screen = gui.getClass().getMethod("screen").invoke(gui);
            if (screen == null
                    || !"net.minecraft.client.gui.screens.TitleScreen"
                    .equals(screen.getClass().getName())) {
                return;
            }
            synchronized (MODMENU_TITLE_BUTTONS) {
                // 标题界面可能重新 init；已有同一个水印就不要再叠一层。
                try {
                    java.util.List<?> children =
                            (java.util.List<?>) screenClass.getMethod("children").invoke(screen);
                    for (Object child : children) {
                        try {
                            Object childMessage = child.getClass()
                                    .getMethod("getMessage").invoke(child);
                            if (childMessage != null
                                    && TITLE_WATERMARK.equals(childMessage.toString())) {
                                return;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            Class<?> componentClass = Class.forName("net.minecraft.network.chat.Component");
            Object message = componentClass.getMethod("literal", String.class)
                    .invoke(null, TITLE_WATERMARK);
            Class<?> fontClass = Class.forName("net.minecraft.client.gui.Font");
            Object font = mcClass.getField("font").get(mc);
            int textWidth = (Integer) fontClass.getMethod("width", String.class)
                    .invoke(font, TITLE_WATERMARK);
            int screenWidth = screenClass.getField("width").getInt(screen);
            int screenHeight = screenClass.getField("height").getInt(screen);
            Class<?> stringWidgetClass = Class.forName(
                    "net.minecraft.client.gui.components.StringWidget");
            Object widget = stringWidgetClass.getConstructor(
                            int.class, int.class, int.class, int.class,
                            componentClass, fontClass)
                    .newInstance(screenWidth - textWidth - 6, screenHeight - 20,
                            textWidth, 9, message, font);
            try {
                stringWidgetClass.getMethod("setAlpha", float.class)
                        .invoke(widget, 0.85f);
            } catch (Throwable ignored) {
            }
            Class<?> listenerClass = Class.forName(
                    "net.minecraft.client.gui.components.events.GuiEventListener");
            java.lang.reflect.Method add = null;
            for (Class<?> c = screen.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    add = c.getDeclaredMethod("addRenderableWidget", listenerClass);
                    break;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (add == null) {
                System.out.println("[hook] ModWeft watermark: addRenderableWidget not found");
                return;
            }
            add.setAccessible(true);
            add.invoke(screen, widget);
            System.out.println("[hook] ModWeft watermark added: " + TITLE_WATERMARK
                    + " at " + (screenWidth - textWidth - 6) + "," + (screenHeight - 20));
        } catch (Throwable t) {
            System.out.println("[hook] ModWeft watermark failed: " + t);
        }
    }

    /**
     * ModMenu 的 MixinTitleScreen 依赖 ScreenExtensions；如果 TitleScreen 在
     * mixin 配置登记前就被加载，Mixin 不会再补。这里不依赖 mixin，直接在
     * 标题界面加一个 “Mods” 按钮，点开 com.terraformersmc.modmenu.gui.ModsScreen。
     */
    private static void addModMenuButton() {
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                return;
            }
            Object gui = mcClass.getField("gui").get(mc);
            Class<?> screenClass = Class.forName("net.minecraft.client.gui.screens.Screen");
            Object screen = gui.getClass().getMethod("screen").invoke(gui);
            if (screen == null
                    || !"net.minecraft.client.gui.screens.TitleScreen"
                    .equals(screen.getClass().getName())) {
                return;
            }
            synchronized (MODMENU_TITLE_BUTTONS) {
                // TitleScreen.init 可能被调用两次；第二次会 clearWidgets。
                // 这里不按 screen 实例只加一次，而是检查当前 children 是否已有
                // “Mods” 按钮，没有就重新加，保证最后一次 init 后按钮存在。
                try {
                    java.util.List<?> children =
                            (java.util.List<?>) screenClass.getMethod("children").invoke(screen);
                    for (Object child : children) {
                        try {
                            Object childMessage = child.getClass()
                                    .getMethod("getMessage").invoke(child);
                            if (childMessage != null
                                    && "Mods".equals(childMessage.toString())) {
                                return;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            Class<?> componentClass = Class.forName("net.minecraft.network.chat.Component");
            Object message = componentClass.getMethod("literal", String.class)
                    .invoke(null, "Mods");
            Class<?> onPressClass = Class.forName(
                    "net.minecraft.client.gui.components.Button$OnPress");
            Object onPress = java.lang.reflect.Proxy.newProxyInstance(
                    Hook.class.getClassLoader(),
                    new Class<?>[]{onPressClass},
                    (proxy, method, args) -> {
                        openModsScreen(mcClass, mc, gui, screenClass, screen);
                        return null;
                    });
            Class<?> buttonClass = Class.forName(
                    "net.minecraft.client.gui.components.Button");
            Object builder = buttonClass.getMethod("builder", componentClass, onPressClass)
                    .invoke(null, message, onPress);
            int height = screenClass.getField("height").getInt(screen);
            builder = builder.getClass().getMethod("bounds", int.class, int.class,
                    int.class, int.class).invoke(builder, 6, height - 80, 70, 20);
            Object button = builder.getClass().getMethod("build").invoke(builder);
            Class<?> listenerClass = Class.forName(
                    "net.minecraft.client.gui.components.events.GuiEventListener");
            java.lang.reflect.Method add = null;
            for (Class<?> c = screen.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    add = c.getDeclaredMethod("addRenderableWidget", listenerClass);
                    break;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (add == null) {
                System.out.println("[hook] ModMenu button: addRenderableWidget not found");
                return;
            }
            add.setAccessible(true);
            add.invoke(screen, button);
            System.out.println("[hook] ModMenu button added to title screen");
            if (Boolean.getBoolean("mcbridge.testModsScreen")) {
                openModsScreen(mcClass, mc, gui, screenClass, screen);
            }
        } catch (Throwable t) {
            System.out.println("[hook] ModMenu button failed: " + t);
        }
    }

    private static void openModsScreen(Class<?> mcClass, Object mc, Object gui,
                                       Class<?> screenClass, Object parent) {
        try {
            Class<?> modsScreenClass = Class.forName(
                    "com.terraformersmc.modmenu.gui.ModsScreen");
            Object modsScreen = modsScreenClass.getConstructor(screenClass)
                    .newInstance(parent);
            gui.getClass().getMethod("setScreen", screenClass).invoke(gui, modsScreen);
            System.out.println("[hook] ModsScreen opened");
        } catch (Throwable t) {
            System.out.println("[hook] ModsScreen failed: " + t);
            Throwable cause = t.getCause();
            if (cause != null) {
                System.out.println("[hook] ModsScreen cause: " + cause);
            }
        }
    }

    /** Main.main entry: Fabric main entrypoints must run before Minecraft.<init>. */
    public static void metaMain(String marker) {
        if (Boolean.getBoolean("mcbridge.meta")) {
            try {
                MetaHost.startMain();
            } catch (Throwable t) {
                System.out.println("[meta][fabric] Main.main startMain failed: " + t);
                t.printStackTrace(System.out);
            }
        }
        record(marker);
    }

    public static void record(String marker) {
        // 标题界面每帧都会走这里；第一帧交给加载页后直接返回，
        // 既不刷 [injected] 日志，也不让每帧都去碰计数 Map。
        if ("agent:title-frame".equals(marker)) {
            LoadingScreen.titleFrameReady();
            return;
        }
        // 这里绝不能整段加锁。曾经 record 是 synchronized，结果：
        // 渲染线程在 TitleScreen 钩子里调 createFreshLevel，然后等服务器线程建完世界；
        // 服务器线程走到 loadLevel 尾部又要进 record —— 同一把类锁，双向等待，直接死锁。
        // 调用记录只保留计数，不再把所有 marker 存进列表：Holder.value 这类
        // 每区块几千次的钩子会把 List<String> 堆到 GB 级。
        Integer oldN = LOG_COUNTS.get(marker); int n = (oldN == null ? 0 : oldN) + 1; LOG_COUNTS.put(marker, n);
        logInjected(marker, n);
        if ("agent:Main.main".equals(marker)) {
            // 主类起来了，但注册表还没 bootstrap。
            // 这一跳绝不能跑模组的 onInitialize：那时任何 Registry.register
            // 都会撞 "Not bootstrapped (called from registry minecraft:game_event)"。
            // 真正的时机在 BuiltInRegistries.bootStrap() 入口，见下一条。
            System.out.println("[loader] mods scanned, init deferred to registry window");
        }
        if ("agent:registry-window".equals(marker)) {
            // BuiltInRegistries.bootStrap() 的第一条指令。
            // 注册表已经建好、还没 freeze，模组现在初始化才注册得进去。
            System.out.println("[hook] registry window hit, entries=" + ModLoader.entryCount());
            ModLoader.startAll();
        }
        if ("agent:client-init".equals(marker)) {
            // Minecraft 构造器尾部：Minecraft.getInstance() 和 Window 都已可用。
            ModLoader.startClientAll();
        }
        if ("agent:title-init".equals(marker)) {
            // 主菜单构造完成，加载页可以退场了。
            LoadingScreen.titleReady();
            addModMenuButton();
            addVersionWatermark();
            // 回到主菜单意味着世界已经关掉；服务端停机的两个事件在这里收尾。
            ModLoader.fireFabricServerStoppedIfNeeded();
        }
        Runnable hook = ModLoader.hookFor(marker);
        if (hook != null) {
            try {
                hook.run();
            } catch (Throwable t) {
                System.out.println("[hook] " + marker + " failed: " + t);
            }
        }
    }

    /**
     * 带 this 的版本：注入序列是 ldc_w marker / aload_0 / invokestatic。
     * 用在必须拿到被调用对象本身的注入点上 —— 目前只有 PackRepository.reload()，
     * 要把模组的资源包塞进它自己的 sources。
     *
     * target 用 Object 收，是为了让这个类（和它引用的 ResourcePackBridge）
     * 在加载时对 Minecraft 零依赖 —— agent jar 挂在 bootstrap 上，
     * 那会儿 Minecraft 的类根本还不存在。
     */
    private static void logInjected(String marker, int n) {
        if (n <= LOG_LIMIT) {
            System.out.println("[injected] " + marker);
        } else if (n == LOG_LIMIT + 1) {
            System.out.println("[injected] " + marker + " ... (further logs suppressed)");
        }
    }

    private static volatile boolean blockStateMissLogged;
    private static int blockStateAddCount;

    /** 区块调色板序列化直接查 BLOCK_STATE_REGISTRY，缺登记会写出 -1。这里补登记。 */
    public static void noteBlockStateId(String marker, Object state) {
        if (state == null) {
            return;
        }
        try {
            Class<?> blockClass = Class.forName("net.minecraft.world.level.block.Block");
            java.lang.reflect.Field registryField = blockClass.getField("BLOCK_STATE_REGISTRY");
            Object registry = registryField.get(null);
            Class<?> idMapClass = Class.forName("net.minecraft.core.IdMapper");
            int id = (int) idMapClass.getMethod("getId", Object.class).invoke(registry, state);
            if (id >= 0) {
                return;
            }
            String extra = "";
            try {
                Object block = state.getClass().getMethod("getBlock").invoke(state);
                extra = " block=" + block
                        + " blockIdentity=" + System.identityHashCode(block);
            } catch (Throwable ignored) {
            }
            try {
                idMapClass.getMethod("add", Object.class).invoke(registry, state);
                int newId = (int) idMapClass.getMethod("getId", Object.class).invoke(registry, state);
                int count = ++blockStateAddCount;
                if (count <= 12 || count % 1000 == 0) {
                    System.out.println("[probe] late block state registered n=" + count
                            + " " + state + " id=" + newId + extra);
                }
                if (!blockStateMissLogged) {
                    blockStateMissLogged = true;
                    new Throwable("block-state-miss").printStackTrace(System.out);
                }
            } catch (Throwable t) {
                if (!blockStateMissLogged) {
                    blockStateMissLogged = true;
                    System.out.println("[probe] late add failed for " + state + ": " + t + extra);
                }
            }
        } catch (Throwable t) {
            System.out.println("[probe] noteBlockStateId failed: " + t);
        }
    }

    private static volatile boolean idMissLogged;

    /** 只在真正拿到非法 id 时留证据；正常 byIdOrThrow 每帧调用很多次。 */
    public static void noteIdMiss(Object idMap, int id) {
        if (id >= 0 && id != -1) {
            return;
        }
        if (idMissLogged) {
            return;
        }
        idMissLogged = true;
        System.out.println("[probe] IdMap.byIdOrThrow id=" + id
                + " map=" + (idMap == null ? "null" : idMap.getClass().getName())
                + " thread=" + Thread.currentThread().getName());
        new Throwable("id-miss").printStackTrace(System.out);
    }

    /** 原版 EntityModelSet.vanilla() 只认识 minecraft: 图层，Fabric 的
     *  ModelLayerRegistry 把模组图层放在 ModelLayerImpl.PROVIDERS 里；这里合并
     *  原版 LayerDefinitions 和 Fabric provider，避免 "Missing layer definitions"。 */
    private static Object ENTITY_MODEL_SET;

    @SuppressWarnings("unchecked")
    public static Object createEntityModelSet() {
        if (ENTITY_MODEL_SET != null) {
            return ENTITY_MODEL_SET;
        }
        java.util.Map<Object, Object> roots = new java.util.LinkedHashMap<>();
        try {
            Class<?> modelLayers = Class.forName("net.minecraft.client.model.geom.ModelLayers");
            java.lang.reflect.Field allF = modelLayers.getDeclaredField("ALL_MODELS");
            allF.setAccessible(true);
            java.util.Set<Object> all = (java.util.Set<Object>) allF.get(null);
            java.util.Set<Object> saved = new java.util.LinkedHashSet<>(all);
            // createRoots 会校验 ALL_MODELS 里的每个 key 都有定义；先只留原版 key。
            all.removeIf(k -> !String.valueOf(k).startsWith("minecraft:"));
            Class<?> defs = Class.forName("net.minecraft.client.model.geom.LayerDefinitions");
            roots = new java.util.LinkedHashMap<>(
                    (java.util.Map<Object, Object>) defs.getMethod("createRoots").invoke(null));
            all.clear();
            all.addAll(saved);
            if (!hasFabricClass("net/fabricmc/fabric/impl/client/rendering/ModelLayerImpl.class")) {
                Class<?> setC = Class.forName("net.minecraft.client.model.geom.EntityModelSet");
                Object result = setC.getConstructor(java.util.Map.class).newInstance(roots);
                ENTITY_MODEL_SET = result;
                System.out.println("[hook] vanilla EntityModelSet, roots=" + roots.size());
                return result;
            }
            Class<?> impl = Class.forName(
                    "net.fabricmc.fabric.impl.client.rendering.ModelLayerImpl");
            java.util.Map<Object, Object> providers =
                    (java.util.Map<Object, Object>) impl.getField("PROVIDERS").get(null);
            Class<?> layerProvider = Class.forName(
                    "net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry$TexturedLayerDefinitionProvider");
            java.lang.reflect.Method createLayer = layerProvider.getMethod("createLayerDefinition");
            for (java.util.Map.Entry<Object, Object> e : providers.entrySet()) {
                Object definition = createLayer.invoke(e.getValue());
                roots.put(e.getKey(), definition);
            }
            java.util.Map<Object, Object> armorProviders =
                    (java.util.Map<Object, Object>) impl.getField("ARMOR_PROVIDERS").get(null);
            Class<?> armorProvider = Class.forName(
                    "net.fabricmc.fabric.api.client.rendering.v1.ModelLayerRegistry$TexturedArmorModelSetProvider");
            java.lang.reflect.Method createArmor = armorProvider.getMethod("createArmorModelSet");
            for (java.util.Map.Entry<Object, Object> e : armorProviders.entrySet()) {
                Object locations = e.getKey();
                Object definitions = createArmor.invoke(e.getValue());
                Class<?> builderC = Class.forName("com.google.common.collect.ImmutableMap$Builder");
                Object builder = Class.forName("com.google.common.collect.ImmutableMap")
                        .getMethod("builder").invoke(null);
                locations.getClass().getMethod("putFrom",
                        definitions.getClass(), builderC).invoke(locations, definitions, builder);
                roots.putAll((java.util.Map<Object, Object>) builder.getClass()
                        .getMethod("build").invoke(builder));
            }
            Class<?> setC = Class.forName("net.minecraft.client.model.geom.EntityModelSet");
            java.lang.reflect.Constructor<?> ctor = setC.getConstructor(java.util.Map.class);
            System.out.println("[hook] EntityModelSet merged, roots=" + roots.size()
                    + ", providers=" + providers.size() + ", armor=" + armorProviders.size());
            Object result = ctor.newInstance(roots);
            ENTITY_MODEL_SET = result;
            return result;
        } catch (Throwable t) {
            System.out.println("[hook] createEntityModelSet failed: " + t);
            t.printStackTrace(System.out);
            try {
                Class<?> setC = Class.forName("net.minecraft.client.model.geom.EntityModelSet");
                return setC.getConstructor(java.util.Map.class).newInstance(roots);
            } catch (Throwable t2) {
                System.out.println("[hook] createEntityModelSet fallback failed: " + t2);
                return null;
            }
        }
    }

    /** Fabric KeyMapping API 在 GameOptions 建好后拒绝注册；TF 的按键注册晚了一步。
     *  这里绕过检查，直接把 KeyMapping 收进 MODDED_KEY_BINDINGS，保证入口能跑完。 */
    @SuppressWarnings("unchecked")
    public static Object registerLateKeyMapping(Object binding, Object context) {
        try {
            Class<?> c = Class.forName(
                    "net.fabricmc.fabric.impl.client.keymapping.KeyMappingRegistryImpl");
            java.lang.reflect.Field f = c.getDeclaredField("MODDED_KEY_BINDINGS");
            f.setAccessible(true);
            ((java.util.List<Object>) f.get(null)).add(binding);
            System.out.println("[hook] late key mapping registered");
        } catch (Throwable t) {
            System.out.println("[hook] late key mapping failed: " + t);
        }
        return binding;
    }

    /** Fabric Rendering 的 ModelLayersAccessor 桩：反射拿 ModelLayers.ALL_MODELS。 */
    @SuppressWarnings("unchecked")
    public static java.util.Set<Object> getModelLayers() {
        try {
            Class<?> c = Class.forName("net.minecraft.client.model.geom.ModelLayers");
            java.lang.reflect.Field f = c.getDeclaredField("ALL_MODELS");
            f.setAccessible(true);
            return (java.util.Set<Object>) f.get(null);
        } catch (Throwable t) {
            System.out.println("[hook] getModelLayers failed: " + t);
            return java.util.Set.of();
        }
    }

    /** Fabric Rendering 的 AtlasManagerAccessor 桩：直接反射拿 KNOWN_ATLASES。 */
    @SuppressWarnings("unchecked")
    public static List<Object> getKnownAtlases() {
        try {
            Class<?> c = Class.forName(
                    "net.minecraft.client.resources.model.sprite.AtlasManager");
            java.lang.reflect.Field f = c.getDeclaredField("KNOWN_ATLASES");
            f.setAccessible(true);
            List<Object> vanilla = new java.util.ArrayList<>((List<Object>) f.get(null));
            if (!hasFabricClass("net/fabricmc/fabric/impl/client/rendering/AtlasRegistryImpl.class")) {
                return vanilla;
            }
            try {
                Class<?> impl = Class.forName(
                        "net.fabricmc.fabric.impl.client.rendering.AtlasRegistryImpl");
                java.lang.reflect.Field rf = impl.getDeclaredField("REGISTERED_CONFIGS");
                rf.setAccessible(true);
                List<Object> extra = (List<Object>) rf.get(null);
                for (Object config : extra) {
                    Object id = config.getClass().getMethod("textureId").invoke(config);
                    boolean dup = false;
                    for (Object old : vanilla) {
                        Object oldId = old.getClass().getMethod("textureId").invoke(old);
                        if (java.util.Objects.equals(id, oldId)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        vanilla.add(config);
                    }
                }
                System.out.println("[hook] known atlases merged: vanilla+" + extra.size()
                        + " -> " + vanilla.size());
            } catch (Throwable t) {
                System.out.println("[hook] fabric atlas merge skipped: " + t);
            }
            return vanilla;
        } catch (Throwable t) {
            System.out.println("[hook] getKnownAtlases failed: " + t);
            return List.of();
        }
    }

    /** Fabric Particles 的 mixin 处理类在 `this` 上调 initialize，本加载器转发不了 this；
     *  这里直接用目标 ParticleResources 调同一个初始化入口。 */
    public static void initFabricParticleProviders(Object target) {
        try {
            Class<?> c = Class.forName(
                    "net.fabricmc.fabric.impl.client.particle.ParticleProviderRegistryImpl");
            Object instance = c.getField("INSTANCE").get(null);
            Class<?> resources = Class.forName("net.minecraft.client.particle.ParticleResources");
            c.getMethod("initialize", resources).invoke(instance, target);
            System.out.println("[hook] fabric particle provider sprite sets initialized");
        } catch (Throwable t) {
            System.out.println("[hook] fabric particle init failed: " + t);
        }
    }

    public static void recordCall(String marker) {
        recordCall(marker, null);
    }

    public static void recordCall(String marker, Object target) {
        Integer oldN = LOG_COUNTS.get(marker); int n = (oldN == null ? 0 : oldN) + 1; LOG_COUNTS.put(marker, n); logInjected(marker, n);
        if (marker.startsWith("agent:fabric-server-")) {
            ModLoader.fireFabricServerMarker(marker, target);
            return;
        }
        if (marker.startsWith("agent:entity-id")) {
            ensureEntityId(target);
        }
        if (marker.startsWith("agent:ensure-intrusive")) {
            ensureIntrusiveHolders(target);
        }
        if (marker.startsWith("agent:ensure-intrusive")) {
            String s = String.valueOf(target);
            if (s.contains("wood_palettes") || s.contains("speleothem")) {
                System.out.println("[hook] intrusive " + s);
            }
        }
        if (marker.startsWith("agent:log-register")) {
            String s = String.valueOf(target);
            if (s.contains("wood_palettes") || s.contains("speleothem")) {
                System.out.println("[hook] register " + s);
            }
        }
        if (marker.startsWith("agent:resolve-holder")) {
            resolveHolder(target);
        }
        if (marker.startsWith("agent:bind-freeze")) {
            bindAllHolders(target);
        }
        if (marker.startsWith("agent:bind-task")) {
            bindTask(target);
        }
        // 带目标的钩子优先：它需要 this 才能同步 @Shadow 字段。
        java.util.function.Consumer<Object> targetHook = ModLoader.targetHookFor(marker);
        if (targetHook != null) {
            try {
                targetHook.accept(target);
            } catch (Throwable t) {
                System.out.println("[hook] " + marker + " failed: " + t);
            }
            return;
        }
        record(marker);
        if ("agent:pack-reload".equals(marker)) {
            ResourcePackBridge.install(target);
        }
        if ("agent:tacz-reload".equals(marker)) {
            reloadTaczAssets();
        }
    }

    /** 兼容旧调用方：不再保存逐次调用明细，只保留计数。 */
    public static List<String> calls() {
        return List.of();
    }

    public static void registerBuiltin(String registryField, String id, Object value) {
        try {
            Class<?> c = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            java.lang.reflect.Field f = c.getDeclaredField(registryField);
            f.setAccessible(true);
            Object reg = f.get(null);
            Class<?> idc = Class.forName("net.minecraft.resources.Identifier");
            Object ident = idc.getMethod("parse", String.class).invoke(null, id);
            Object existing = reg.getClass().getMethod("get", idc).invoke(reg, ident);
            if (existing instanceof java.util.Optional<?> opt && opt.isPresent()) {
                return;
            }
            try {
                Object hasKey = reg.getClass().getMethod("containsKey", idc).invoke(reg, ident);
                if (Boolean.TRUE.equals(hasKey)) {
                    return;
                }
            } catch (NoSuchMethodException ignored) {
            }
            Class<?> rkc = Class.forName("net.minecraft.resources.ResourceKey");
            Object key = rkc.getMethod("create", Class.forName("net.minecraft.resources.ResourceKey"),
                    idc).invoke(null, reg.getClass().getMethod("key").invoke(reg), ident);
            Class<?> wrc = Class.forName("net.minecraft.core.WritableRegistry");
            Class<?> ric = Class.forName("net.minecraft.core.RegistrationInfo");
            Object builtIn = ric.getField("BUILT_IN").get(null);
            java.lang.reflect.Method register = wrc.getMethod("register",
                    rkc, Object.class, ric);
            register.invoke(reg, key, value, builtIn);
            System.out.println("[hook] registered " + id + " into " + registryField);
        } catch (Throwable t) {
            System.out.println("[hook] register " + id + " failed: " + t.getCause());
            t.printStackTrace(System.out);
        }
    }

    public static void registerAllStaticFields(String registryField, String className,
                                               String[] overrides) {
        try {
            Class<?> c = Class.forName(className);
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || !java.lang.reflect.Modifier.isPublic(f.getModifiers())) {
                    continue;
                }
                Object value = f.get(null);
                if (value == null) {
                    continue;
                }
                String field = f.getName();
                String id = field.toLowerCase(java.util.Locale.ROOT);
                if (overrides != null) {
                    for (int i = 0; i + 1 < overrides.length; i += 2) {
                        if (overrides[i].equals(field)) {
                            id = overrides[i + 1];
                            break;
                        }
                    }
                }
                registerBuiltin(registryField, "twilightforest:" + id, value);
            }
        } catch (Throwable t) {
            System.out.println("[hook] registerAllStaticFields " + className + " failed: " + t);
        }
    }

    public static void registerAllStaticFieldsOfType(String registryField, String className,
                                                     String typeName, String[] overrides) {
        try {
            Class<?> c = Class.forName(className);
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || !java.lang.reflect.Modifier.isPublic(f.getModifiers())
                        || !f.getType().getName().equals(typeName)) {
                    continue;
                }
                Object value = f.get(null);
                if (value == null) {
                    continue;
                }
                String id = f.getName().toLowerCase(java.util.Locale.ROOT);
                if (overrides != null) {
                    for (int i = 0; i + 1 < overrides.length; i += 2) {
                        if (overrides[i].equals(f.getName())) {
                            id = overrides[i + 1];
                            break;
                        }
                    }
                }
                registerBuiltin(registryField, "twilightforest:" + id, value);
            }
        } catch (Throwable t) {
            System.out.println("[hook] registerAllStaticFieldsOfType " + className + " failed: " + t);
        }
    }

    public static void registerCodecFields(String registryField, String className,
                                            String fieldTypeName) {
        try {
            Class<?> c = Class.forName(className);
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || !java.lang.reflect.Modifier.isPublic(f.getModifiers())
                        || !f.getType().getName().equals(fieldTypeName)) {
                    continue;
                }
                Object holder = f.get(null);
                if (holder == null) {
                    continue;
                }
                Object codec = holder.getClass().getMethod("codec").invoke(holder);
                String id = f.getName().toLowerCase(java.util.Locale.ROOT);
                registerBuiltin(registryField, "twilightforest:" + id, codec);
            }
        } catch (Throwable t) {
            System.out.println("[hook] registerCodecFields " + className + " failed: " + t);
        }
    }

    public static void applyFabricIngredientCodec() {
        if (!hasFabricClass("net/fabricmc/fabric/mixin/recipe/ingredient/IngredientMixin.class")) {
            return;
        }
        try {
            Class<?> mixin = Class.forName("net.fabricmc.fabric.mixin.recipe.ingredient.IngredientMixin");
            Class<?> ingredient = Class.forName("net.minecraft.world.item.crafting.Ingredient");
            Object vanillaCodec = ingredient.getField("CODEC").get(null);
            java.lang.reflect.Field mixinCodec = mixin.getField("CODEC");
            mixinCodec.set(null, vanillaCodec);
            java.lang.reflect.Method injectCodec = mixin.getDeclaredMethod(
                    "injectCodec", Class.forName("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"));
            injectCodec.setAccessible(true);
            injectCodec.invoke(null, new Object[]{null});
            Object combined = mixinCodec.get(null);
            replaceStaticFinal(ingredient, ingredient.getField("CODEC"), combined);
            System.out.println("[hook] Ingredient.CODEC extended at class init");
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) c = t.getCause();
            System.out.println("[hook] ingredient codec init failed: " + c);
        }
    }

    public static void initFabricRecipe() {
        if (!hasFabricClass("net/fabricmc/fabric/impl/recipe/ingredient/CustomIngredientInit.class")) {
            return;
        }
        try {
            Class<?> c = Class.forName("net.fabricmc.fabric.impl.recipe.ingredient.CustomIngredientInit");
            Object init = c.getConstructor().newInstance();
            c.getMethod("onInitialize").invoke(init);
            System.out.println("[hook] Fabric custom ingredient serializers initialized");

            // Fabric 的 IngredientMixin 负责把 fabric:type 接进 Ingredient.CODEC。
            // 本加载器没有跑 Fabric API 自己的 mixin，这里直接复用它算好的 codec。
            Class<?> mixin = Class.forName("net.fabricmc.fabric.mixin.recipe.ingredient.IngredientMixin");
            Class<?> ingredient = Class.forName("net.minecraft.world.item.crafting.Ingredient");
            Object vanillaCodec = ingredient.getField("CODEC").get(null);
            java.lang.reflect.Field mixinCodec = mixin.getField("CODEC");
            mixinCodec.set(null, vanillaCodec);
            java.lang.reflect.Method injectCodec = mixin.getDeclaredMethod(
                    "injectCodec", Class.forName("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"));
            injectCodec.setAccessible(true);
            injectCodec.invoke(null, new Object[]{null});
            Object combined = mixinCodec.get(null);
            replaceStaticFinal(ingredient, ingredient.getField("CODEC"), combined);
            System.out.println("[hook] Ingredient.CODEC extended with Fabric custom ingredients");
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) c = t.getCause();
            System.out.println("[hook] Fabric recipe init failed: " + c);
        }
    }

    public static void bindTask(Object task) {
        try {
            Class<?> c = task.getClass();
            java.lang.reflect.Field f = null;
            for (Class<?> k = c; k != null && f == null; k = k.getSuperclass()) {
                try { f = k.getDeclaredField("registry"); } catch (NoSuchFieldException ignored) {}
            }
            if (f == null) return;
            f.setAccessible(true);
            Object registry = f.get(task);
            if (registry != null) bindAllHolders(registry);
        } catch (Throwable t) {
            System.out.println("[hook] bindTask failed: " + t);
        }
    }

    public static void bindAllHolders(Object registry) {
        try {
            Class<?> mc = registry.getClass();
            java.lang.reflect.Field byKeyF = findField(mc, "byKey");
            java.lang.reflect.Field byValueF = findField(mc, "byValue");
            java.lang.reflect.Field unregF = findField(mc, "unregisteredIntrusiveHolders");
            if (byKeyF == null || byValueF == null || unregF == null) return;
            byKeyF.setAccessible(true);
            byValueF.setAccessible(true);
            unregF.setAccessible(true);
            java.util.Map<?, ?> byKey = (java.util.Map<?, ?>) byKeyF.get(registry);
            java.util.Map<?, ?> byValue = (java.util.Map<?, ?>) byValueF.get(registry);
            java.util.Map<?, ?> unreg = (java.util.Map<?, ?>) unregF.get(registry);
            String rk;
            try { rk = String.valueOf(registry.getClass().getMethod("key").invoke(registry)); }
            catch (Throwable t) { rk = "?"; }
            if (rk.contains("recipe")) {
                System.out.println("[hook] freeze-enter " + rk + " class=" + registry.getClass().getName());
            }

            // unregistered intrusive holders: bind them from their map key, then clear the map
            // so freeze() does not reject leftovers.
            bindUnregistered(unreg);

            // byValue 里的 holder 才是注册时真正返回给调用方的那个。
            // 只按 byKey 绑会漏掉“同一个 key 存在新旧两个 holder”的情况，
            // 例如 Attributes 的静态 Holder 在 registry 建立阶段就拿到了。
            int boundByValue = bindByValue(byValue);

            // Build ResourceKey -> value from byValue, matching each holder's own key.
            java.util.Map<Object, Object> keyToValue = buildKeyToValue(byValue, mc);

            int[] counts = bindByKey(byKey, keyToValue);
            int unboundBefore = counts[0];
            int boundNow = counts[1];
            if (rk.contains("wood_palettes") || rk.contains("speleothem") || unboundBefore > 0) {
                System.out.println("[hook] freeze " + rk + " byKey=" + byKey.size()
                        + " byValue=" + byValue.size() + " unboundBefore=" + unboundBefore
                        + " boundNow=" + boundNow + " byValueBound=" + boundByValue);
            }
            if (unboundBefore > boundNow && rk.contains("wood_palettes")) {
                populateCustomRegistry(registry, "twilightforest.init.custom.WoodPalettes");
            }
            if (unboundBefore > boundNow && rk.contains("structure_speleothem_settings")) {
                populateCustomRegistry(registry, "twilightforest.init.custom.StructureSpeleothemConfigs");
            }
            if (unboundBefore > boundNow) {
                bindByPath(registry);
            }
            if (rk.contains("minecraft:recipe")) {
                dropUnboundRecipes(byKey);
            }
            ensureBlockStateIds(registry);
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) c = t.getCause();
            System.out.println("[hook] bindAllHolders failed: " + c);
            if (c != t) c.printStackTrace(System.out);
        }
    }

    private static java.lang.reflect.Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static boolean isBound(Object holder) {
        try {
            return Boolean.TRUE.equals(holder.getClass().getMethod("isBound").invoke(holder));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void bindHolder(Object holder, Object value) throws Exception {
        java.lang.reflect.Method bind = holder.getClass().getDeclaredMethod("bindValue", Object.class);
        bind.setAccessible(true);
        bind.invoke(holder, value);
    }

    private static void bindUnregistered(java.util.Map<?, ?> unreg) throws Exception {
        if (unreg == null) return;
        for (java.util.Map.Entry<?, ?> e : unreg.entrySet()) {
            bindHolder(e.getValue(), e.getKey());
        }
        unreg.clear();
    }

    private static int bindByValue(java.util.Map<?, ?> byValue) throws Exception {
        int bound = 0;
        for (java.util.Map.Entry<?, ?> e : byValue.entrySet()) {
            Object holder = e.getValue();
            if (isBound(holder)) continue;
            bindHolder(holder, e.getKey());
            bound++;
        }
        return bound;
    }

    private static java.util.Map<Object, Object> buildKeyToValue(
            java.util.Map<?, ?> byValue, Class<?> mc) {
        java.util.Map<Object, Object> keyToValue = new java.util.HashMap<>();
        java.lang.reflect.Field keyField = null;
        if (!byValue.isEmpty()) {
            keyField = findField(byValue.values().iterator().next().getClass(), "key");
        } else {
            keyField = findField(mc, "key");
        }
        if (keyField == null) return keyToValue;
        keyField.setAccessible(true);
        for (java.util.Map.Entry<?, ?> e : byValue.entrySet()) {
            try {
                Object k = keyField.get(e.getValue());
                if (k != null) keyToValue.put(k, e.getKey());
            } catch (Throwable ignored) {
            }
        }
        return keyToValue;
    }

    private static int[] bindByKey(java.util.Map<?, ?> byKey,
                                   java.util.Map<Object, Object> keyToValue) throws Exception {
        int unboundBefore = 0;
        int boundNow = 0;
        for (java.util.Map.Entry<?, ?> e : byKey.entrySet()) {
            Object holder = e.getValue();
            if (isBound(holder)) continue;
            unboundBefore++;
            Object value = keyToValue.get(e.getKey());
            if (value != null) {
                bindHolder(holder, value);
                boundNow++;
            }
        }
        return new int[]{unboundBefore, boundNow};
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void dropUnboundRecipes(java.util.Map<?, ?> byKey) {
        int removed = 0;
        java.util.Iterator<?> it = byKey.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<?, ?> e = (java.util.Map.Entry<?, ?>) it.next();
            if (!isBound(e.getValue())) {
                ((java.util.Iterator) it).remove();
                removed++;
            }
        }
        if (removed > 0) System.out.println("[hook] dropped " + removed + " unbound recipe holder(s)");
    }

    /**
     * 暮色森林的方块在自家构造器里建好 BlockState，却没进 Block.BLOCK_STATE_REGISTRY；
     * 区块调色板调 IdMap.getId 会得到 -1，写成网络包后客户端 byIdOrThrow(-1) 断线。
     * 在 BLOCK registry 冻结时一次性补齐，顺便初始化渲染缓存，避免渲染线程拿到空 shape。
     */
    private static volatile boolean blockStateRegistrySynced;

    private static synchronized void ensureBlockStateIds(Object registry) {
        if (blockStateRegistrySynced) {
            return;
        }
        try {
            Class<?> builtin = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Object blockRegistry = builtin.getField("BLOCK").get(null);
            if (registry != blockRegistry) {
                return;
            }
            Object stateRegistry = Class.forName("net.minecraft.world.level.block.Block")
                    .getField("BLOCK_STATE_REGISTRY").get(null);
            Class<?> idMapper = Class.forName("net.minecraft.core.IdMapper");
            java.lang.reflect.Method getId = idMapper.getMethod("getId", Object.class);
            java.lang.reflect.Method add = idMapper.getMethod("add", Object.class);
            int total = 0;
            int added = 0;
            int cacheInit = 0;
            for (Object block : (Iterable<?>) blockRegistry) {
                Object definition;
                try {
                    definition = block.getClass().getMethod("getStateDefinition").invoke(block);
                } catch (Throwable t) {
                    continue;
                }
                java.util.List<?> states;
                try {
                    states = (java.util.List<?>) definition.getClass()
                            .getMethod("getPossibleStates").invoke(definition);
                } catch (Throwable t) {
                    continue;
                }
                for (Object state : states) {
                    total++;
                    int id = (int) getId.invoke(stateRegistry, state);
                    if (id < 0) {
                        add.invoke(stateRegistry, state);
                        added++;
                        try {
                            state.getClass().getMethod("initCache").invoke(state);
                            cacheInit++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            System.out.println("[hook] block-state registry synced total=" + total
                    + " added=" + added + " cacheInit=" + cacheInit
                    + " size=" + idMapper.getMethod("size").invoke(stateRegistry));
            if (added > 0) {
                blockStateRegistrySynced = true;
            }
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) c = t.getCause();
            System.out.println("[hook] ensureBlockStateIds failed: " + c);
        }
    }

    /**
     * Match remaining unbound holders by the path part of their resource key.
     * Twilight Forest's bootstrap keys use the mod namespace, while the datapack
     * aliases them under "twilight:"; path still identifies the entry.
     */
    private static void bindByPath(Object registry) {
        try {
            Class<?> mc = registry.getClass();
            java.lang.reflect.Field byKeyF = null, byValueF = null;
            for (Class<?> c = mc; c != null && byKeyF == null; c = c.getSuperclass()) {
                try { byKeyF = c.getDeclaredField("byKey"); } catch (NoSuchFieldException ignored) {}
            }
            for (Class<?> c = mc; c != null && byValueF == null; c = c.getSuperclass()) {
                try { byValueF = c.getDeclaredField("byValue"); } catch (NoSuchFieldException ignored) {}
            }
            if (byKeyF == null || byValueF == null) return;
            byKeyF.setAccessible(true);
            byValueF.setAccessible(true);
            java.util.Map<?, ?> byKey = (java.util.Map<?, ?>) byKeyF.get(registry);
            java.util.Map<?, ?> byValue = (java.util.Map<?, ?>) byValueF.get(registry);
            java.util.Map<String, Object> pathToValue = new java.util.HashMap<>();
            java.lang.reflect.Field keyField = null;
            if (!byValue.isEmpty()) {
                for (Class<?> c = byValue.values().iterator().next().getClass();
                     c != null && keyField == null; c = c.getSuperclass()) {
                    try { keyField = c.getDeclaredField("key"); } catch (NoSuchFieldException ignored) {}
                }
            }
            if (keyField == null) return;
            keyField.setAccessible(true);
            for (java.util.Map.Entry<?, ?> e : byValue.entrySet()) {
                Object k = keyField.get(e.getValue());
                if (k != null) pathToValue.put(pathOf(k), e.getKey());
            }
            int fixed = 0;
            for (java.util.Map.Entry<?, ?> e : byKey.entrySet()) {
                Object holder = e.getValue();
                boolean bound;
                try { bound = Boolean.TRUE.equals(holder.getClass().getMethod("isBound").invoke(holder)); }
                catch (Throwable t) { bound = false; }
                if (bound) continue;
                Object value = pathToValue.get(pathOf(e.getKey()));
                if (value != null) {
                    java.lang.reflect.Method bind = holder.getClass().getDeclaredMethod("bindValue", Object.class);
                    bind.setAccessible(true);
                    bind.invoke(holder, value);
                    fixed++;
                }
            }
            if (fixed > 0) System.out.println("[hook] path-bound " + fixed + " holder(s)");
        } catch (Throwable t) {
            System.out.println("[hook] bindByPath failed: " + t);
        }
    }

    private static String pathOf(Object resourceKey) {
        try {
            Object id = resourceKey.getClass().getMethod("identifier").invoke(resourceKey);
            return String.valueOf(id.getClass().getMethod("getPath").invoke(id));
        } catch (Throwable t) {
            String s = String.valueOf(resourceKey);
            return s.substring(s.indexOf('/') + 1);
        }
    }

    /**
     * Fill an empty custom registry from the mod's own bootstrap() method.
     * The data pack path is currently not feeding these two registries, but the
     * mod ships the same values as a bootstrap context; reuse that so freeze()
     * sees real values instead of unbound holders created by tag references.
     */
    private static void populateCustomRegistry(Object registry, String bootstrapClass) {
        try {
            for (Class<?> c = registry.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField("unregisteredIntrusiveHolders");
                    f.setAccessible(true);
                    f.set(registry, null);
                    break;
                } catch (NoSuchFieldException ignored) {}
            }
            Class<?> bc = Class.forName("net.minecraft.data.worldgen.BootstrapContext");
            Class<?> rkc = Class.forName("net.minecraft.resources.ResourceKey");
            Class<?> wrc = Class.forName("net.minecraft.core.WritableRegistry");
            Class<?> ric = Class.forName("net.minecraft.core.RegistrationInfo");
            Object builtin = ric.getField("BUILT_IN").get(null);
            java.lang.reflect.Method register = wrc.getMethod("register", rkc, Object.class, ric);
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    bc.getClassLoader(), new Class<?>[]{bc},
                    (p, m, args) -> {
                        if ("register".equals(m.getName()) && args != null && args.length == 2) {
                            return register.invoke(registry, args[0], args[1], builtin);
                        }
                        if ("toString".equals(m.getName())) return "mcbridge-bootstrap";
                        if ("hashCode".equals(m.getName())) return System.identityHashCode(p);
                        if ("equals".equals(m.getName())) return p == args[0];
                        return null;
                    });
            Class<?> mod = Class.forName(bootstrapClass);
            mod.getMethod("bootstrap", bc).invoke(null, proxy);
            System.out.println("[hook] bootstrapped " + bootstrapClass + " into custom registry");
        } catch (Throwable t) {
            Throwable c = t;
            if (t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null) c = t.getCause();
            System.out.println("[hook] bootstrap " + bootstrapClass + " failed: " + c);
        }
    }

    public static void installFabricDynamicRegistries() {
        try {
            Class<?> impl = Class.forName(
                    "net.fabricmc.fabric.impl.registry.sync.DynamicRegistriesImpl");
            Class<?> loader = Class.forName("net.minecraft.resources.RegistryDataLoader");
            Object world = impl.getMethod("getWorldRegistries").invoke(null);
            Object reloadable = impl.getMethod("getReloadableRegistries").invoke(null);
            java.lang.reflect.Field wf = loader.getDeclaredField("WORLD_REGISTRIES");
            wf.setAccessible(true);
            replaceStaticFinal(loader, wf, new java.util.ArrayList<>(
                    (java.util.Collection<?>) world));
            java.lang.reflect.Field rf = loader.getDeclaredField("RELOADABLE_REGISTRIES");
            rf.setAccessible(true);
            replaceStaticFinal(loader, rf, new java.util.ArrayList<>(
                    (java.util.Collection<?>) reloadable));
            System.out.println("[hook] fabric dynamic registries installed: world="
                    + ((java.util.Collection<?>) world).size()
                    + " reloadable=" + ((java.util.Collection<?>) reloadable).size());
        } catch (Throwable t) {
            System.out.println("[hook] installFabricDynamicRegistries failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    public static void fixCreativeTabPositions() {
        try {
            Class<?> cmt = Class.forName("net.minecraft.world.item.CreativeModeTab");
            Class<?> bic = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            Object reg = bic.getField("CREATIVE_MODE_TAB").get(null);
            Class<?> rowType = Class.forName("net.minecraft.world.item.CreativeModeTab$Row");
            Object top = rowType.getEnumConstants()[0];
            java.lang.reflect.Field rowF = cmt.getDeclaredField("row");
            java.lang.reflect.Field colF = cmt.getDeclaredField("column");
            rowF.setAccessible(true);
            colF.setAccessible(true);
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            long rowOff = (Long) uc.getMethod("objectFieldOffset", java.lang.reflect.Field.class)
                    .invoke(unsafe, rowF);
            long colOff = (Long) uc.getMethod("objectFieldOffset", java.lang.reflect.Field.class)
                    .invoke(unsafe, colF);
            java.util.List<Object> tabs = new java.util.ArrayList<>();
            for (Object tab : (Iterable<?>) reg) {
                tabs.add(tab);
            }
            int next = 100;
            for (Object tab : tabs) {
                java.lang.reflect.Method rowM = tab.getClass().getMethod("row");
                java.lang.reflect.Method colM = tab.getClass().getMethod("column");
                Object row = rowM.invoke(tab);
                int col = (Integer) colM.invoke(tab);
                Object key = reg.getClass().getMethod("getKey", Object.class).invoke(reg, tab);
                String keyText = String.valueOf(key);
                if (row == null || col < 0 || keyText.contains("twilightforest:")) {
                    uc.getMethod("putObject", Object.class, long.class, Object.class)
                            .invoke(unsafe, tab, rowOff, top);
                    uc.getMethod("putInt", Object.class, long.class, int.class)
                            .invoke(unsafe, tab, colOff, next++);
                }
            }
            System.out.println("[hook] creative tab positions fixed, extra=" + (next - 100));
        } catch (Throwable t) {
            System.out.println("[hook] fixCreativeTabPositions failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    public static void registerEntityDataSerializer(Object id, Object serializer) {
        try {
            Object map = getEntityDataSerializers();
            map.getClass().getMethod("add", Object.class).invoke(map, serializer);
        } catch (Throwable t) {
            System.out.println("[hook] registerEntityDataSerializer " + id + " failed: " + t);
        }
    }

    public static Object getEntityDataSerializers() {
        try {
            Class<?> c = Class.forName("net.minecraft.network.syncher.EntityDataSerializers");
            java.lang.reflect.Field f = c.getDeclaredField("SERIALIZERS");
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            System.out.println("[hook] getEntityDataSerializers failed: " + t);
            return null;
        }
    }

    public static void installRegistryData(String keyClass, String keyField,
                                             String codecClass, String codecField) {
        try {
            Class<?> kc = Class.forName(keyClass);
            Object key = kc.getField(keyField).get(null);
            Class<?> cc = Class.forName(codecClass);
            Object codec = cc.getField(codecField).get(null);
            Class<?> rd = Class.forName("net.minecraft.resources.RegistryDataLoader$RegistryData");
            Class<?> rv = Class.forName("net.minecraft.resources.RegistryValidator");
            Object none = rv.getMethod("none").invoke(null);
            Class<?> rkc = Class.forName("net.minecraft.resources.ResourceKey");
            Class<?> codecType = Class.forName("com.mojang.serialization.Codec");
            Object data = rd.getConstructor(rkc, codecType, rv).newInstance(key, codec, none);
            Class<?> loader = Class.forName("net.minecraft.resources.RegistryDataLoader");
            for (String fieldName : new String[]{"WORLD_REGISTRIES", "DIMENSION_REGISTRIES",
                    "RELOADABLE_REGISTRIES"}) {
                try {
                    java.lang.reflect.Field f = loader.getDeclaredField(fieldName);
                    f.setAccessible(true);
                    Object list = f.get(null);
                    java.util.List<Object> copy = new java.util.ArrayList<>(
                            (java.util.Collection<?>) list);
                    copy.add(data);
                    replaceStaticFinal(loader, f, copy);
                    System.out.println("[hook] registry data " + key + " -> " + fieldName);
                } catch (Throwable t) {
                    System.out.println("[hook] registry data " + key + " " + fieldName + " failed: " + t);
                }
            }
        } catch (Throwable t) {
            System.out.println("[hook] installRegistryData " + keyField + " failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void replaceStaticFinal(Class<?> owner, java.lang.reflect.Field f, Object value)
            throws Exception {
        Class<?> uc = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        Object base = uc.getMethod("staticFieldBase", java.lang.reflect.Field.class)
                .invoke(unsafe, f);
        long off = (Long) uc.getMethod("staticFieldOffset", java.lang.reflect.Field.class)
                .invoke(unsafe, f);
        uc.getMethod("putObject", Object.class, long.class, Object.class)
                .invoke(unsafe, base, off, value);
    }

    public static void registerBuiltinCodecField(String registryField, String id,
                                                   String className, String fieldName) {
        try {
            Class<?> c = Class.forName(className);
            java.lang.reflect.Field f = c.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object holder = f.get(null);
            Object codec = holder.getClass().getMethod("codec").invoke(holder);
            registerBuiltin(registryField, id, codec);
        } catch (Throwable t) {
            System.out.println("[hook] register codec " + id + " failed: " + t);
        }
    }

    public static void registerBuiltinField(String registryField, String id,
                                            String className, String fieldName) {
        try {
            Class<?> c = Class.forName(className);
            Object value = c.getField(fieldName).get(null);
            registerBuiltin(registryField, id, value);
        } catch (Throwable t) {
            System.out.println("[hook] register field " + className + "#" + fieldName + " failed: " + t);
        }
    }

    public static void checkRegistryKey(String fieldName, String id) {
        try {
            Class<?> c = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            java.lang.reflect.Field f = c.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object reg = f.get(null);
            Class<?> idc = Class.forName("net.minecraft.resources.Identifier");
            Object ident = idc.getMethod("parse", String.class).invoke(null, id);
            java.lang.reflect.Method get = reg.getClass().getMethod("get", idc);
            Object opt = get.invoke(reg, ident);
            System.out.println("[hook] registry " + fieldName + " get(" + id + ") = " + opt);
        } catch (Throwable t) {
            System.out.println("[hook] check registry " + fieldName + " failed: " + t);
        }
    }

    public static void dumpRegistryNulls(String fieldName) {
        try {
            Class<?> c = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            java.lang.reflect.Field f = c.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object reg = f.get(null);
            if (reg == null) {
                System.out.println("[hook] registry " + fieldName + " = null");
                return;
            }
            java.lang.reflect.Field byIdF = null;
            Class<?> rc = reg.getClass();
            while (rc != null && byIdF == null) {
                try {
                    byIdF = rc.getDeclaredField("byId");
                } catch (NoSuchFieldException ignored) {
                    rc = rc.getSuperclass();
                }
            }
            if (byIdF == null) {
                System.out.println("[hook] registry " + fieldName + " byId field missing");
                return;
            }
            byIdF.setAccessible(true);
            Object byId = byIdF.get(reg);
            if (!(byId instanceof java.util.List<?> list)) {
                System.out.println("[hook] registry " + fieldName + " byId type " + byId);
                return;
            }
            int nulls = 0;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) == null) {
                    nulls++;
                }
            }
            System.out.println("[hook] registry " + fieldName + " size=" + list.size()
                    + " nulls=" + nulls);
        } catch (Throwable t) {
            System.out.println("[hook] dump registry " + fieldName + " failed: " + t);
        }
    }

    /**
     * Fabric API 的 BuiltInRegistriesAccessor 需要读 private static WRITABLE_REGISTRY。
     * 这类静态 @Accessor 不走 mixin 合并，直接在 Hook 里反射取字段最稳。
     */
    public static Object getBuiltinWritableRegistry() {
        try {
            Class<?> c = Class.forName("net.minecraft.core.registries.BuiltInRegistries");
            java.lang.reflect.Field f = c.getDeclaredField("WRITABLE_REGISTRY");
            f.setAccessible(true);
            return f.get(null);
        } catch (Throwable t) {
            System.out.println("[hook] get WRITABLE_REGISTRY failed: " + t);
            return null;
        }
    }

    private static volatile java.lang.invoke.VarHandle HOLDER_VALUE_VH;

    /** Holder.Reference.value() 的极轻量探针：已绑定直接返回，未绑定才走反查。 */
    public static void resolveHolderProbe(String marker, Object holder) {
        if (holder == null) {
            return;
        }
        try {
            Class<?> hc = holder.getClass();
            if (HOLDER_FIELD_CLASS != hc) {
                cacheHolderFields(hc);
            }
            java.lang.invoke.VarHandle vh = HOLDER_VALUE_VH;
            if (vh == null) {
                vh = java.lang.invoke.MethodHandles.privateLookupIn(hc,
                        java.lang.invoke.MethodHandles.lookup())
                        .findVarHandle(hc, "value", Object.class);
                HOLDER_VALUE_VH = vh;
            }
            if (vh.get(holder) != null) {
                return;
            }
        } catch (Throwable ignored) {
        }
        resolveHolder(holder);
    }

    private static volatile Class<?> HOLDER_FIELD_CLASS;
    private static volatile java.lang.reflect.Field HOLDER_VALUE_F;
    private static volatile java.lang.reflect.Field HOLDER_OWNER_F;
    private static volatile java.lang.reflect.Field HOLDER_KEY_F;

    private static synchronized void cacheHolderFields(Class<?> c) throws Exception {
        if (HOLDER_FIELD_CLASS == c) {
            return;
        }
        java.lang.reflect.Field v = c.getDeclaredField("value");
        v.setAccessible(true);
        java.lang.reflect.Field o = c.getDeclaredField("owner");
        o.setAccessible(true);
        java.lang.reflect.Field k = c.getDeclaredField("key");
        k.setAccessible(true);
        HOLDER_VALUE_F = v;
        HOLDER_OWNER_F = o;
        HOLDER_KEY_F = k;
        HOLDER_FIELD_CLASS = c;
    }

    /**
     * 后注册的 Holder.Reference 不会走 freeze() 的 bindValue 流程，value 一直是 null。
     * 在 value() 入口按 owner+key 反查注册表，把值写回 holder，再让原方法正常返回。
     */
    private static boolean resolveHolder(Object holder) {
        if (holder == null) {
            return false;
        }
        try {
            Class<?> hc = holder.getClass();
            if (HOLDER_FIELD_CLASS != hc) {
                cacheHolderFields(hc);
            }
            java.lang.reflect.Field valueF = HOLDER_VALUE_F;
            if (valueF.get(holder) != null) {
                return true;
            }
            java.lang.reflect.Field ownerF = HOLDER_OWNER_F;
            Object owner = ownerF.get(holder);
            java.lang.reflect.Field keyF = HOLDER_KEY_F;
            keyF.setAccessible(true);
            Object key = keyF.get(holder);
            String keyStr = String.valueOf(key);
            if (keyStr.contains("max_health")) {
                System.out.println("[hook] resolve max_health target=" + holder
                        + " owner=" + owner + " valueNull=" + (valueF.get(holder) == null));
            }
            Integer oldN = HOLDER_LOGS.get("n"); int n = (oldN == null ? 0 : oldN) + 1; HOLDER_LOGS.put("n", n);
            if (n <= 20) {
                System.out.println("[hook] holder.value class=" + holder.getClass().getName()
                        + " key=" + key + " owner=" + owner);
            }
            if (owner == null || key == null) {
                return false;
            }
            Object raw = null;
            try {
                java.lang.reflect.Field byValueF = null;
                Class<?> oc = owner.getClass();
                while (oc != null && byValueF == null) {
                    try {
                        byValueF = oc.getDeclaredField("byValue");
                    } catch (NoSuchFieldException ignored) {
                        oc = oc.getSuperclass();
                    }
                }
                if (byValueF != null) {
                    byValueF.setAccessible(true);
                    Object bv = byValueF.get(owner);
                    if (bv instanceof java.util.Map<?, ?> map) {
                        for (java.util.Map.Entry<?, ?> e : map.entrySet()) {
                            if (e.getValue() == holder) {
                                raw = e.getKey();
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            java.lang.reflect.Method getValue = null;
            for (java.lang.reflect.Method m : owner.getClass().getMethods()) {
                if ("getValue".equals(m.getName()) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0].getName().equals("net.minecraft.resources.ResourceKey")) {
                    getValue = m;
                    break;
                }
            }
            if (getValue == null) {
                if (String.valueOf(key).contains("clone_count")) {
                    System.out.println("[hook] no getValue(ResourceKey) on " + owner.getClass().getName());
                }
                return false;
            }
            Object v = raw;
            if (v == null) {
                v = getValue.invoke(owner, key);
            }
            if (v == null) {
                if (String.valueOf(key).contains("clone_count")) {
                    System.out.println("[hook] getValue returned null for " + key
                            + " owner=" + owner.getClass().getName());
                }
                return false;
            }
            java.lang.reflect.Method bind = null;
            for (java.lang.reflect.Method m : holder.getClass().getDeclaredMethods()) {
                if ("bindValue".equals(m.getName()) && m.getParameterCount() == 1) {
                    bind = m;
                    break;
                }
            }
            if (bind != null) {
                bind.setAccessible(true);
                try {
                    bind.invoke(holder, v);
                    if (String.valueOf(key).contains("clone_count")) {
                        System.out.println("[hook] bound clone_count via bindValue");
                    }
                } catch (Throwable t) {
                    System.out.println("[hook] bindValue failed for " + key + ": " + t.getCause());
                    return false;
                }
            } else {
                valueF.set(holder, v);
                if (String.valueOf(key).contains("clone_count")) {
                    System.out.println("[hook] bound clone_count via field");
                }
            }
            return true;
        } catch (Throwable t) {
            Throwable c = t.getCause() == null ? t : t.getCause();
            Integer failN = HOLDER_LOGS.get("fail"); int failCount = (failN == null ? 0 : failN) + 1; HOLDER_LOGS.put("fail", failCount); if (failCount <= 10) {
                System.out.println("[hook] resolve holder failed: " + c);
            }
            return false;
        }
    }

    /**
     * frozen 之后 MappedRegistry 会把 unregisteredIntrusiveHolders 置空，
     * createIntrusiveHolder 于是直接抛 "This registry can't create intrusive holders"。
     * 在它入口把这张表重新挂上，原有的 computeIfAbsent 逻辑就能继续工作。
     */
    private static void ensureIntrusiveHolders(Object registry) {
        if (!ModLoader.isLateWindow() || registry == null) {
            return;
        }
        try {
            java.lang.reflect.Field f = null;
            Class<?> c = registry.getClass();
            while (c != null && f == null) {
                try {
                    f = c.getDeclaredField("unregisteredIntrusiveHolders");
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                }
            }
            if (f == null) {
                System.out.println("[hook] ensure intrusive holders: field not found on "
                        + registry.getClass().getName());
                return;
            }
            f.setAccessible(true);
            if (f.get(registry) == null) {
                f.set(registry, new java.util.IdentityHashMap<>());
                System.out.println("[hook] intrusive holder map restored for "
                        + registry.getClass().getName());
            }
        } catch (Throwable t) {
            System.out.println("[hook] ensure intrusive holders failed: " + t);
        }
    }

    // ---- @Redirect 的静态桥入口 ---------------------------------------
    // 调用点被改写成 invokestatic 上面追加的 static 方法，那个方法只做一件事：
    // 把 receiver 和 marker 交给 Hook.redirectXxx，由它找回 mixin 的处理方法。
    // 返回类型不同的几条重载放在这里，桥方法不需要装箱逻辑。

    public static void redirectVoid(Object receiver, String marker) {
        Object ignored = ModLoader.redirectValue(marker, receiver);
    }

    public static int redirectInt(Object receiver, String marker) {
        Object v = ModLoader.redirectValue(marker, receiver);
        return v instanceof Number n ? n.intValue() : 0;
    }

    public static long redirectLong(Object receiver, String marker) {
        Object v = ModLoader.redirectValue(marker, receiver);
        return v instanceof Number n ? n.longValue() : 0L;
    }

    public static float redirectFloat(Object receiver, String marker) {
        Object v = ModLoader.redirectValue(marker, receiver);
        return v instanceof Number n ? n.floatValue() : 0F;
    }

    public static double redirectDouble(Object receiver, String marker) {
        Object v = ModLoader.redirectValue(marker, receiver);
        return v instanceof Number n ? n.doubleValue() : 0D;
    }

    public static Object redirectRef(Object receiver, String marker) {
        return ModLoader.redirectValue(marker, receiver);
    }

    // 带参数的版本：桥把 receiver + 原参数打成 Object[] 交过来。
    // 为什么顺序是 (marker, receiver, args)：桥里先压 marker 再压 receiver
    // 和数组，栈顺序更省指令（少一次 swap）。
    public static Object redirectArgs(String marker, Object receiver, Object[] args) {
        return ModLoader.redirectValue(marker, receiver, args);
    }

    /** 静态目标调用没有 receiver：桥直接压 marker 和参数数组。 */
    public static Object redirectStaticArgs(String marker, Object[] args) {
        if ("mcbridge:tab-set-page".equals(marker)) {
            renderTabSetPage(args[0], ((Number) args[1]).intValue());
            return null;
        }
        if ("mcbridge:tab-get-page".equals(marker)) {
            return renderTabGetPage(args[0]);
        }
        if ("mcbridge:tab-set-row".equals(marker)) {
            renderTabSetRow(args[0], args[1]);
            return null;
        }
        if ("mcbridge:tab-set-column".equals(marker)) {
            renderTabSetColumn(args[0], ((Number) args[1]).intValue());
            return null;
        }
        return ModLoader.redirectValueStatic(marker, args);
    }

    /** CreativeModeTabAccessor 未织入时的兜底：直接改 CreativeModeTab.row 字段。 */
    public static void renderTabSetRow(Object tab, Object row) {
        try {
            java.lang.reflect.Field f = tab.getClass().getDeclaredField("row");
            f.setAccessible(true);
            f.set(tab, row);
        } catch (Throwable t) {
            System.out.println("[loader] renderTabSetRow failed: " + t);
        }
    }

    /** CreativeModeTabAccessor 未织入时的兜底：直接改 CreativeModeTab.column 字段。 */
    public static void renderTabSetColumn(Object tab, int column) {
        try {
            java.lang.reflect.Field f = tab.getClass().getDeclaredField("column");
            f.setAccessible(true);
            f.setInt(tab, column);
        } catch (Throwable t) {
            System.out.println("[loader] renderTabSetColumn failed: " + t);
        }
    }

    /** 目标类上的接口桥入口：转给共享 mixin 实例的同名方法。 */
    public static Object callMixin(Object target, String mixinClass, String methodName,
                                   String methodDesc, Object[] args) {
        return ModLoader.callMixin(target, mixinClass, methodName, methodDesc, args);
    }

    /**
     * Sodium 的 LevelRendererMixin#sodium$replace 会把 viewArea 设成 IgnoringViewArea；
     * 当这条注入链因为 handler 提前返回等原因没留下 viewArea 时，repositionCamera
     * 会直接 NPE。这里在镜头重定位前补一个最小可用的 IgnoringViewArea。
     */
    public static void fixSodiumViewArea(Object levelRenderer) {
        try {
            Class<?> targetClass = levelRenderer.getClass();
            java.lang.reflect.Field viewAreaField = targetClass.getDeclaredField("viewArea");
            java.lang.reflect.Field dispatcherField = targetClass.getDeclaredField("sectionRenderDispatcher");
            java.lang.reflect.Field buffersField = targetClass.getDeclaredField("renderBuffers");
            java.lang.reflect.Field graphField = targetClass.getDeclaredField("sectionOcclusionGraph");
            viewAreaField.setAccessible(true);
            dispatcherField.setAccessible(true);
            buffersField.setAccessible(true);
            graphField.setAccessible(true);
            if (viewAreaField.get(levelRenderer) != null) {
                return;
            }
            // Sodium 的 renderer 在 LevelRendererMixin#init 里创建，但正常路径的
            // renderer.reload() 没跑过，RenderSectionManager 还是 null。
            // 兜底时补一次 reload，让 renderSectionManager 真正建立。
            if (!sodiumRendererReloaded) {
                Object mixin = ModLoader.sharedMixinByClass(
                        "net.caffeinemc.mods.sodium.mixin.core.render.world.LevelRendererMixin", false);
                if (mixin != null) {
                    try {
                        java.lang.reflect.Field rendererField = mixin.getClass().getDeclaredField("renderer");
                        rendererField.setAccessible(true);
                        Object renderer = rendererField.get(mixin);
                        if (renderer != null) {
                            // reload() 在 level 为 null 时直接 return，先 setLevel。
                            Object level = null;
                            try {
                                java.lang.reflect.Field lf = targetClass.getDeclaredField("level");
                                lf.setAccessible(true);
                                level = lf.get(levelRenderer);
                            } catch (Throwable ignored) {
                            }
                            if (level == null) {
                                try {
                                    Object mc = Class.forName("net.minecraft.client.Minecraft")
                                            .getMethod("getInstance").invoke(null);
                                    java.lang.reflect.Field lf = mc.getClass().getDeclaredField("level");
                                    lf.setAccessible(true);
                                    level = lf.get(mc);
                                } catch (Throwable ignored) {
                                }
                            }
                            if (level != null) {
                                renderer.getClass().getMethod("setLevel",
                                        Class.forName("net.minecraft.client.multiplayer.ClientLevel"))
                                        .invoke(renderer, level);
                            }
                            renderer.getClass().getMethod("reload").invoke(renderer);
                            sodiumRendererReloaded = true;
                            System.out.println("[loader] Sodium renderer.reload() done on "
                                    + renderer.getClass().getSimpleName()
                                    + " level=" + (level == null ? "null" : level.getClass().getSimpleName()));
                        }
                    } catch (Throwable t) {
                        System.out.println("[loader] Sodium renderer.reload() failed: "
                                + (t.getCause() == null ? t : t.getCause()));
                    }
                }
            }
            Object dispatcher = dispatcherField.get(levelRenderer);
            if (dispatcher == null) {
                Class<?> dispatcherClass = Class.forName(
                        "net.caffeinemc.mods.sodium.client.util.IgnoringSectionRenderDispatcher");
                Object executor = Class.forName("net.minecraft.util.Util")
                        .getMethod("backgroundExecutor").invoke(null);
                Class<?> executorType = Class.forName("net.minecraft.util.Util")
                        .getMethod("backgroundExecutor").getReturnType();
                java.util.function.Consumer<Object> noop = ignored -> { };
                java.lang.reflect.Constructor<?> ctor = dispatcherClass.getConstructor(
                        executorType,
                        buffersField.getType(),
                        Class.forName("net.minecraft.client.renderer.chunk.SectionCompiler"),
                        java.util.function.Consumer.class);
                dispatcher = ctor.newInstance(executor, buffersField.get(levelRenderer),
                        null, noop);
                dispatcherField.set(levelRenderer, dispatcher);
            }
            Class<?> viewAreaClass = Class.forName(
                    "net.caffeinemc.mods.sodium.client.util.IgnoringViewArea");
            Object viewArea = viewAreaClass.getConstructor(
                    Class.forName("net.minecraft.client.renderer.chunk.SectionRenderDispatcher"))
                    .newInstance(dispatcher);
            viewAreaField.set(levelRenderer, viewArea);
            try {
                graphField.getType().getMethod("waitAndReset",
                        Class.forName("net.minecraft.client.renderer.ViewArea"))
                        .invoke(graphField.get(levelRenderer), viewArea);
            } catch (Throwable ignored) {
            }
            try {
                targetClass.getDeclaredMethod("clearVisibleSections").invoke(levelRenderer);
            } catch (Throwable ignored) {
            }
            if (!viewAreaRepairLogged) {
                viewAreaRepairLogged = true;
                System.out.println("[loader] repaired Sodium viewArea=" + viewArea
                        + " on LevelRenderer@" + System.identityHashCode(levelRenderer));
            }
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            if (!viewAreaFailureLogged) {
                viewAreaFailureLogged = true;
                System.out.println("[loader] repair Sodium viewArea failed: " + cause);
            }
        }
    }

    private static Object minecraftInstance() {
        try {
            return Class.forName("net.minecraft.client.Minecraft")
                    .getMethod("getInstance").invoke(null);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    public static Object bakedQuadSprite(Object quad) {
        try {
            Object info = quad.getClass().getMethod("materialInfo").invoke(quad);
            return info == null ? null : info.getClass().getMethod("sprite").invoke(info);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int bakedQuadTintIndex(Object quad) {
        try {
            Object info = quad.getClass().getMethod("materialInfo").invoke(quad);
            return info == null ? 0 : (int) info.getClass().getMethod("tintIndex").invoke(info);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int bakedQuadLightEmission(Object quad) {
        try {
            Object info = quad.getClass().getMethod("materialInfo").invoke(quad);
            return info == null ? 0 : (int) info.getClass().getMethod("lightEmission").invoke(info);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static Object bakedQuadDirection(Object quad) {
        try {
            return quad.getClass().getMethod("direction").invoke(quad);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int bakedQuadFlags(Object quad) {
        try {
            Object direction = bakedQuadDirection(quad);
            if (direction == null) {
                direction = Class.forName("net.minecraft.core.Direction").getField("UP").get(null);
            }
            Class<?> modelQuadView = Class.forName(
                    "net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView");
            Class<?> dirClass = Class.forName("net.minecraft.core.Direction");
            Class<?> flags = Class.forName(
                    "net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFlags");
            return (int) flags.getMethod("getQuadFlags", modelQuadView, dirClass)
                    .invoke(null, quad, direction);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static Object bakedQuadNormalFace(Object quad) {
        try {
            Object direction = bakedQuadDirection(quad);
            Class<?> facing = Class.forName(
                    "net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing");
            if (direction == null) {
                direction = Class.forName("net.minecraft.core.Direction").getField("UP").get(null);
            }
            return facing.getMethod("fromDirection", Class.forName("net.minecraft.core.Direction"))
                    .invoke(null, direction);
        } catch (Throwable t) {
            return null;
        }
    }

    public static int bakedQuadFaceNormal(Object quad) {
        try {
            Object direction = bakedQuadDirection(quad);
            Class<?> facing = Class.forName(
                    "net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing");
            if (direction == null) {
                direction = Class.forName("net.minecraft.core.Direction").getField("UP").get(null);
            }
            Object face = facing.getMethod("fromDirection", Class.forName("net.minecraft.core.Direction"))
                    .invoke(null, direction);
            return face == null ? 0 : (int) face.getClass().getMethod("getPackedAlignedNormal").invoke(face);
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int bakedQuadMaxLight(Object quad, int light) {
        try {
            Class<?> util = Class.forName("net.minecraft.util.LightCoordsUtil");
            return (int) util.getMethod("lightCoordsWithEmission", int.class, int.class)
                    .invoke(null, light, bakedQuadLightEmission(quad));
        } catch (Throwable t) {
            return light;
        }
    }

    /**
     * PalettedContainer 的 sodium$unpack 走目标实例自己的 strategy/data/storage/palette，
     * 不再经过共享 mixin 实例；否则字段不同步会把 Holder 往 BlockState[] 里塞，
     * 也会出现 strategy.entryCount 与输出数组长度不一致。
     */
    public static void unpackPalettedContainer(Object target, Object[] out) {
        unpackPalettedContainerRange(target, out, 0, 0, 0, 15, 15, 15);
    }

    public static void unpackPalettedContainerRange(Object target, Object[] out,
                                                    int minX, int minY, int minZ,
                                                    int maxX, int maxY, int maxZ) {
        try {
            Object strategy = getInstanceField(target, target.getClass().getName().replace('.', '/'), "strategy");
            Object data = getInstanceField(target, target.getClass().getName().replace('.', '/'), "data");
            if (data == null) {
                throw new IllegalStateException("PalettedContainer has no data");
            }
            Object storage = data.getClass().getMethod("storage").invoke(data);
            Object palette = data.getClass().getMethod("palette").invoke(data);
            java.lang.reflect.Method getIndex = strategy.getClass().getMethod("getIndex", int.class, int.class, int.class);
            java.lang.reflect.Method get = storage.getClass().getMethod("get", int.class);
            java.lang.reflect.Method valueFor = palette.getClass().getMethod("valueFor", int.class);
            int x0 = Math.max(0, minX), x1 = Math.min(15, maxX);
            int y0 = Math.max(0, minY), y1 = Math.min(15, maxY);
            int z0 = Math.max(0, minZ), z1 = Math.min(15, maxZ);
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    for (int x = x0; x <= x1; x++) {
                        int index = (Integer) getIndex.invoke(strategy, x, y, z);
                        if (index < 0 || index >= out.length) continue;
                        int value = (Integer) get.invoke(storage, index);
                        out[index] = valueFor.invoke(palette, value);
                    }
                }
            }
            if (unpackLogCount < 3) {
                unpackLogCount++;
                int nonAir = 0;
                Object sample = null;
                for (Object state : out) {
                    if (state == null) continue;
                    try {
                        if (!(boolean) state.getClass().getMethod("isAir").invoke(state)) {
                            nonAir++;
                            if (sample == null) sample = state;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                System.out.println("[loader] unpack states nonAir=" + nonAir + "/" + out.length
                        + " sample=" + sample);
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new IllegalStateException("PalettedContainer unpack failed", cause);
        } catch (Throwable t) {
            throw new IllegalStateException("PalettedContainer unpack failed", t);
        }
    }

    /**
     * ClientChunkCacheMixin#onChunkLoaded 的 @Inject 因签名带 CallbackInfoReturnable 被跳过，
     * 导致 ChunkTracker 永远为空、RenderSectionManager 拿到 0 个 section。这里直接
     * 按当前已加载 chunk 补 onChunkStatusAdded(x,z,1)，让 setupTerrain 能生成 render section。
     */
    private static void seedSodiumChunkTracker(Object renderer, double px, double pz) {
        try {
            java.lang.reflect.Field levelField = renderer.getClass().getDeclaredField("level");
            levelField.setAccessible(true);
            Object level = levelField.get(renderer);
            if (level == null) {
                return;
            }
            Class<?> holder = Class.forName(
                    "net.caffeinemc.mods.sodium.client.render.chunk.map.ChunkTrackerHolder");
            Object tracker = holder.getMethod("get", level.getClass()).invoke(null, level);
            int pcx = (int) Math.floor(px / 16.0);
            int pcz = (int) Math.floor(pz / 16.0);
            int radius = 8;
            try {
                Object mc = minecraftInstance();
                Object options = mc.getClass().getField("options").get(mc);
                radius = (int) options.getClass().getMethod("getEffectiveRenderDistance")
                        .invoke(options);
            } catch (Throwable ignored) {
            }
            tracker.getClass().getMethod("updateMapCenter", int.class, int.class)
                    .invoke(tracker, pcx, pcz);
            tracker.getClass().getMethod("updateLoadDistance", int.class)
                    .invoke(tracker, radius);
            java.lang.reflect.Method hasChunk = level.getClass().getMethod("hasChunk", int.class, int.class);
            java.lang.reflect.Method add = tracker.getClass().getMethod(
                    "onChunkStatusAdded", int.class, int.class, int.class);
            java.lang.reflect.Method getChunkMethod = level.getClass().getMethod(
                    "getChunk", int.class, int.class);
            java.lang.reflect.Method getSectionIndex = level.getClass().getMethod(
                    "getSectionIndexFromSectionY", int.class);
            int minY = (int) level.getClass().getMethod("getMinSectionY").invoke(level);
            int count = (int) level.getClass().getMethod("getSectionsCount").invoke(level);
            int added = 0;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    int x = pcx + dx;
                    int z = pcz + dz;
                    long key = ((long) x << 32) ^ (z & 0xffffffffL);
                    if (sodiumDataChunks.contains(key) || !(boolean) hasChunk.invoke(level, x, z)) {
                        continue;
                    }
                    Object chunk = getChunkMethod.invoke(level, x, z);
                    Object[] chunkSections = (Object[]) chunk.getClass().getMethod("getSections")
                            .invoke(chunk);
                    boolean hasData = false;
                    for (int i = 0; i < count; i++) {
                        int idx = (int) getSectionIndex.invoke(level, minY + i);
                        Object section = chunkSections[idx];
                        if (!(boolean) section.getClass().getMethod("hasOnlyAir").invoke(section)) {
                            hasData = true;
                            break;
                        }
                    }
                    if (hasData) {
                        add.invoke(tracker, x, z, 3);
                        sodiumDataChunks.add(key);
                        added++;
                    }
                }
            }
            if (sodiumFrameCounter % 300 == 0) {
                System.out.println("[loader] seeded Sodium chunk tracker: " + added
                        + " chunks, dataChunks=" + sodiumDataChunks.size());
            }
            // section 的创建交给 setupTerrain 里的 processChunkEvents：
            // 只有带真实数据的 chunk 才 onChunkStatusAdded，避免提前建成 EMPTY。
        } catch (Throwable t) {
            System.out.println("[loader] seed Sodium chunk tracker failed: "
                    + (t.getCause() == null ? t : t.getCause()));
        }
    }

    /**
     * Sodium 的主渲染入口实际上是 @WrapOperation(LevelRenderer#prepareChunkRenders)。
     * 这里直接把 prepareChunkRenders 整个方法体换成 SodiumWorldRenderer 的等价调用，
     * 避免还没实现通用 @WrapOperation 时画面只剩加载地形。
     */
    public static Object sodiumPrepareChunkRenders(Object levelRenderer, Object modelViewMatrix, boolean flag) {
        try {
            sodiumFrameCounter++;
            Object mixin = ModLoader.sharedMixinByClass(
                    "net.caffeinemc.mods.sodium.mixin.core.render.world.LevelRendererMixin", false);
            if (mixin == null) {
                throw new IllegalStateException("no LevelRendererMixin instance");
            }
            java.lang.reflect.Field rendererField = mixin.getClass().getDeclaredField("renderer");
            rendererField.setAccessible(true);
            Object renderer = rendererField.get(mixin);
            if (renderer == null) {
                throw new IllegalStateException("SodiumWorldRenderer is null");
            }
            if (sodiumFrameCounter <= 100 || sodiumFrameCounter % 20 == 0) {
                try {
                    Object mc = minecraftInstance();
                    Object screen = null;
                    try {
                        Object gui = mc.getClass().getField("gui").get(mc);
                        screen = gui.getClass().getMethod("screen").invoke(gui);
                    } catch (Throwable ignored) {
                    }
                    if (screen == null) {
                        for (java.lang.reflect.Field f : mc.getClass().getDeclaredFields()) {
                            if (Class.forName("net.minecraft.client.gui.screens.Screen")
                                    .isAssignableFrom(f.getType())) {
                                f.setAccessible(true);
                                screen = f.get(mc);
                                break;
                            }
                        }
                    }
                    int totalSections = -1;
                    try {
                        java.lang.reflect.Field rsmField =
                                renderer.getClass().getDeclaredField("renderSectionManager");
                        rsmField.setAccessible(true);
                        Object rsm = rsmField.get(renderer);
                        if (rsm != null) {
                            totalSections = (int) rsm.getClass().getMethod("getTotalSections")
                                    .invoke(rsm);
                        }
                    } catch (Throwable ignored) {
                    }
                    boolean terrainComplete = (boolean) renderer.getClass()
                            .getMethod("isTerrainRenderComplete").invoke(renderer);
                    int visibleChunks = -1;
                    try {
                        visibleChunks = (int) renderer.getClass()
                                .getMethod("getVisibleChunkCount").invoke(renderer);
                    } catch (Throwable ignored) {
                    }
                    float fogCull = -1F;
                    try {
                        java.lang.reflect.Field fogField2 =
                                renderer.getClass().getDeclaredField("lastFogParameters");
                        fogField2.setAccessible(true);
                        Object fogObj = fogField2.get(renderer);
                        if (fogObj != null) {
                            fogCull = (float) fogObj.getClass().getMethod("cullDistance").invoke(fogObj);
                        }
                    } catch (Throwable ignored) {
                    }
                    String screenName = screen == null ? "null" : screen.getClass().getName();
                    int renderDistance = -1;
                    try {
                        java.lang.reflect.Field rdField =
                                renderer.getClass().getDeclaredField("renderDistance");
                        rdField.setAccessible(true);
                        renderDistance = rdField.getInt(renderer);
                    } catch (Throwable ignored) {
                    }
                    String ready = "?";
                    try {
                        java.lang.reflect.Field trackerField =
                                screen.getClass().getDeclaredField("loadTracker");
                        trackerField.setAccessible(true);
                        Object tracker = trackerField.get(screen);
                        ready = String.valueOf(tracker.getClass().getMethod("isLevelReady")
                                .invoke(tracker));
                    } catch (Throwable ignored) {
                    }
                    float cameraPitch = -999F;
                    try {
                        Object gameRenderer3 = mc.getClass().getField("gameRenderer").get(mc);
                        Object camera3 = gameRenderer3.getClass().getMethod("mainCamera").invoke(gameRenderer3);
                        cameraPitch = (float) camera3.getClass().getMethod("xRot").invoke(camera3);
                    } catch (Throwable ignored) {
                    }
                    System.out.println("[loader] sodium frame=" + sodiumFrameCounter
                            + " screen=" + screenName + " ready=" + ready
                            + " sections=" + totalSections + " buildQueueEmpty=" + terrainComplete
                            + " visible=" + visibleChunks + " fogCull=" + fogCull
                            + " rd=" + renderDistance + " pitch=" + cameraPitch);
                } catch (Throwable t) {
                    System.out.println("[loader] sodium diag failed: " + t);
                }
            }

            Object mc0 = minecraftInstance();
            Object gr0 = mc0.getClass().getField("gameRenderer").get(mc0);
            Object projection = null;
            try {
                java.lang.reflect.Field stateField =
                        levelRenderer.getClass().getDeclaredField("levelRenderState");
                stateField.setAccessible(true);
                Object state = stateField.get(levelRenderer);
                Object cameraState0 = state.getClass().getField("cameraRenderState").get(state);
                projection = cameraState0.getClass().getField("projectionMatrix").get(cameraState0);
            } catch (Throwable ignored) {
            }
            if (projection == null) {
                // Sodium 的 GameRendererMixin.projection 是它自己的字段，目标类上并不存在；
                // 这条 fallback 往往拿到 null，只用于诊断。
                projection = gr0.getClass().getMethod("sodium$getProjectionMatrix")
                        .invoke(gr0);
            }
            if (sodiumFrameCounter <= 5) {
                System.out.println("[loader] sodium projection="
                        + (projection == null ? "null" : projection.getClass().getName()));
            }
            Class<?> matricesClass = Class.forName(
                    "net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices");
            Class<?> matrix4fc = Class.forName("org.joml.Matrix4fc");
            Object matrices = matricesClass.getConstructor(matrix4fc, matrix4fc)
                    .newInstance(projection, modelViewMatrix);
            java.lang.reflect.Field matricesField = mixin.getClass().getDeclaredField("matrices");
            matricesField.setAccessible(true);
            matricesField.set(mixin, matrices);

            Object levelState = null;
            Object cameraState = null;
            try {
                java.lang.reflect.Field f = levelRenderer.getClass().getDeclaredField("levelRenderState");
                f.setAccessible(true);
                levelState = f.get(levelRenderer);
            } catch (Throwable ignored) {
            }
            double px = 0, py = 0, pz = 0;
            if (levelState != null) {
                try {
                    cameraState = levelState.getClass().getField("cameraRenderState").get(levelState);
                    Object pos = cameraState.getClass().getField("pos").get(cameraState);
                    px = pos.getClass().getField("x").getDouble(pos);
                    py = pos.getClass().getField("y").getDouble(pos);
                    pz = pos.getClass().getField("z").getDouble(pos);
                } catch (Throwable ignored) {
                }
            }

            // Sodium 的 setupTerrain 原本由 LevelExtractorMixin#cullTerrain 调用；
            // 该 @Inject 带 LocalCapture，当前引擎没注册，导致 RenderSectionManager 不更新、
            // uniform buffer 也不刷新。这里用当前投影/模型矩阵构造 Frustum 并手调一次。
            try {
                Object mc2 = minecraftInstance();
                Object gameRenderer2 = mc2.getClass().getField("gameRenderer").get(mc2);
                Object camera = gameRenderer2.getClass().getMethod("mainCamera").invoke(gameRenderer2);
                Class<?> matrix4fc2 = Class.forName("org.joml.Matrix4fc");
                Class<?> matrix4f = Class.forName("org.joml.Matrix4f");
                Object projection2 = projection;   // 已从 cameraRenderState 取过
                Object frustum = null;
                String cullSource = "none";
                if (cameraState != null) {
                    try {
                        frustum = cameraState.getClass().getField("cullFrustum").get(cameraState);
                        if (frustum != null) cullSource = "camera";
                    } catch (Throwable ignored) {
                    }
                }
                if (frustum == null) {
                    Object proj = projection2;
                    Object view = null;
                    if (cameraState != null) {
                        try {
                            proj = cameraState.getClass().getField("projectionMatrix").get(cameraState);
                            view = cameraState.getClass().getField("viewRotationMatrix").get(cameraState);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (view == null) {
                        view = Class.forName("com.mojang.blaze3d.systems.RenderSystem")
                                .getMethod("getModelViewMatrixCopy").invoke(null);
                    }
                    frustum = Class.forName("net.minecraft.client.renderer.culling.Frustum")
                            .getConstructor(matrix4fc2, matrix4f).newInstance(proj, view);
                    frustum.getClass().getMethod("prepare", double.class, double.class, double.class)
                            .invoke(frustum, px, py, pz);
                    cullSource = "rebuilt";
                }
                if ("1".equals(System.getProperty("mcbridge.sodium.nocull"))) {
                    Object view = null;
                    if (cameraState != null) {
                        try {
                            view = cameraState.getClass().getField("viewRotationMatrix").get(cameraState);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (view == null) {
                        view = Class.forName("com.mojang.blaze3d.systems.RenderSystem")
                                .getMethod("getModelViewMatrixCopy").invoke(null);
                    }
                    frustum = makeHugeFrustum(projection2, view, px, py, pz);
                    cullSource = "all";
                }
                Object viewport = frustum.getClass().getMethod("sodium$createViewport").invoke(frustum);
                if (sodiumFrameCounter <= 5) {
                    System.out.println("[loader] sodium cull frustum source=" + cullSource
                            + " cameraPitch=" + (cameraState == null ? "?" :
                            cameraState.getClass().getField("xRot").getFloat(cameraState)));
                }
                Object cullMatrix = frustum.getClass().getMethod("sodium$getMatrix").invoke(frustum);
                Class<?> fogParametersClass = Class.forName(
                        "net.caffeinemc.mods.sodium.client.util.FogParameters");
                Object fogParameters = fogParametersClass.getField("NONE").get(null);
                try {
                    java.lang.reflect.Field fogRendererField =
                            gameRenderer2.getClass().getDeclaredField("fogRenderer");
                    fogRendererField.setAccessible(true);
                    Object fogRenderer = fogRendererField.get(gameRenderer2);
                    fogParameters = fogRenderer.getClass().getMethod("sodium$getFogParameters")
                            .invoke(fogRenderer);
                } catch (Throwable ignored) {
                }
                Class<?> viewportClass = Class.forName(
                        "net.caffeinemc.mods.sodium.client.render.viewport.Viewport");
                if (sodiumFrameCounter % 30 == 0) {
                    seedSodiumChunkTracker(renderer, px, pz);
                }
                renderer.getClass().getMethod("setupTerrain",
                                camera.getClass(), viewportClass, fogParametersClass,
                                boolean.class, boolean.class, matrix4f)
                        .invoke(renderer, camera, viewport, fogParameters, true, true, cullMatrix);
                try {
                    java.lang.reflect.Field rsmField2 =
                            renderer.getClass().getDeclaredField("renderSectionManager");
                    rsmField2.setAccessible(true);
                    Object rsm2 = rsmField2.get(renderer);
                    if (rsm2 != null) {
                        Object builder = rsm2.getClass().getMethod("getBuilder").invoke(rsm2);
                        boolean empty = (boolean) builder.getClass().getMethod("isBuildQueueEmpty")
                                .invoke(builder);
                        if (!empty) {
                            sodiumSawBuildQueueNonEmpty = true;
                            System.out.println("[loader] Sodium chunk build queue non-empty");
                        } else if (!sodiumLoadingDismissed
                                && (int) rsm2.getClass().getMethod("getTotalSections")
                                .invoke(rsm2) > 0) {
                            // LevelLoadingScreen 等的是 player section 编译完成回调，
                            // 不是 buildQueueEmpty；Sodium 本来会在 player section 完成后触发它。
                            try {
                                Object mc3 = minecraftInstance();
                                Object connection = mc3.getClass().getMethod("getConnection").invoke(mc3);
                                if (connection != null) {
                                    Object callback = connection.getClass()
                                            .getMethod("getPlayerCompiledSectionCallback")
                                            .invoke(connection);
                                    if (callback instanceof Runnable runnable) {
                                        runnable.run();
                                        sodiumPlayerLoadedSignaled = true;
                                        System.out.println("[loader] Sodium player section ready signalled");
                                    } else {
                                        System.out.println("[loader] player section callback is null (state="
                                                + playerLoadState(connection) + ")");
                                    }
                                }
                            } catch (Throwable t) {
                                System.out.println("[loader] player section callback failed: "
                                        + (t.getCause() == null ? t : t.getCause()));
                            }
                            // 26.3 把 loading screen 放在 Gui 的 screen/overlay 上，
                            // 若 tracker 状态没能推进，直接把这一层剥掉，让世界画面露出来。
                            if (!sodiumLoadingDismissed) {
                            try {
                                Object mc3 = minecraftInstance();
                                Object gui = mc3.getClass().getField("gui").get(mc3);
                                Object screen = gui.getClass().getMethod("screen").invoke(gui);
                                Object overlay = gui.getClass().getMethod("overlay").invoke(gui);
                                sodiumLoadingDismissed = true;
                                if (overlay != null) {
                                    System.out.println("[loader] dismiss loading overlay "
                                            + overlay.getClass().getName());
                                    gui.getClass().getMethod("setOverlay",
                                                    Class.forName("net.minecraft.client.gui.screens.Overlay"))
                                            .invoke(gui, new Object[]{null});
                                }
                                if (screen != null && screen.getClass().getName()
                                        .contains("LevelLoadingScreen")) {
                                    System.out.println("[loader] dismiss loading screen "
                                            + screen.getClass().getName());
                                    gui.getClass().getMethod("setScreen",
                                                    Class.forName("net.minecraft.client.gui.screens.Screen"))
                                            .invoke(gui, new Object[]{null});
                                }
                            } catch (Throwable t) {
                                System.out.println("[loader] dismiss loading screen failed: "
                                        + (t.getCause() == null ? t : t.getCause()));
                            }
                            }
                        }
                    }
                } catch (Throwable t) {
                    System.out.println("[loader] Sodium updateChunks manual failed: "
                            + (t.getCause() == null ? t : t.getCause()));
                }
                System.out.println("[loader] Sodium setupTerrain manual ok");
            } catch (Throwable t) {
                System.out.println("[loader] Sodium setupTerrain manual failed: "
                        + (t.getCause() == null ? t : t.getCause()));
            }

            // fogColor 在原 handler 里是 @Local 注入值；这里用近黑透明，只影响雾色。
            Class<?> vector4f = Class.forName("org.joml.Vector4f");
            Object fog = vector4f.getConstructor(float.class, float.class, float.class, float.class)
                    .newInstance(0F, 0F, 0F, 1F);
            renderer.getClass().getMethod("updateFogColor", vector4f)
                    .invoke(renderer, fog);

            // UniformBufferManager 每帧必须 update；缺 setupTerrain 时直接补这一步。
            try {
                Class<?> fogParametersClass = Class.forName(
                        "net.caffeinemc.mods.sodium.client.util.FogParameters");
                Object fogParameters = fogParametersClass.getConstructor(
                                float.class, float.class, float.class, float.class,
                                float.class, float.class, float.class, float.class, float.class)
                        .newInstance(0F, 0F, 0F, 1F, 1000F, 1000F, 1000F, 1000F, 1000F);
                java.lang.reflect.Field fogField = renderer.getClass().getDeclaredField("lastFogParameters");
                fogField.setAccessible(true);
                fogField.set(renderer, fogParameters);
                java.lang.reflect.Field ubmField = renderer.getClass().getDeclaredField("uniformBufferManager");
                ubmField.setAccessible(true);
                Object ubm = ubmField.get(renderer);
                if (ubm != null) {
                    Class<?> cameraTransformClass = Class.forName(
                            "net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform");
                    Object cameraTransform = cameraTransformClass.getConstructor(
                                    double.class, double.class, double.class)
                            .newInstance(px, py, pz);
                    ubm.getClass().getMethod("prepareFrame").invoke(ubm);
                    ubm.getClass().getMethod("update", matricesClass, fogParametersClass, cameraTransformClass)
                            .invoke(ubm, matrices, fogParameters, cameraTransform);
                }
            } catch (Throwable t) {
                System.out.println("[loader] uniform update fallback failed: "
                        + (t.getCause() == null ? t : t.getCause()));
            }
            renderer.getClass().getMethod("prepareChunkRendering", matricesClass,
                            double.class, double.class, double.class)
                    .invoke(renderer, matrices, px, py, pz);

            Class<?> sectionClass = Class.forName(
                    "net.caffeinemc.mods.sodium.client.util.SodiumChunkSection");
            java.lang.reflect.Constructor<?> ctor = sectionClass.getDeclaredConstructor(
                    renderer.getClass(), matricesClass, double.class, double.class, double.class);
            ctor.setAccessible(true);
            return ctor.newInstance(renderer, matrices, px, py, pz);
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            System.out.println("[loader] sodiumPrepareChunkRenders failed: " + cause);
            return null;
        }
    }

    /** @ModifyArg：桥把参数数组和下标交过来，返回替换后的那一个参数。 */
    public static Object modifyArg(String marker, Object[] args, int index) {        return ModLoader.modifyArgValue(marker, args, index);
    }

    // ---- 可取消的 HEAD 注入 -------------------------------------------
    // 注入序列在方法头创建一个 CallbackInfo，交给处理代码；这里返回它是否被 cancel。
    // 返回 true 时，注入点后面的 ifeq 会直接跳到"返回零值"，原方法体不再执行。
    // 参数类型用 Object 而不是 CallbackInfo，是为了让 Hook 对桩类零依赖。
    //
    // 真实 Mixin 的 CallbackInfo 没有无参构造器，只有 (String, boolean)；
    // 所以由 Hook 统一创建，注入字节码只调这两个工厂，避免依赖构造器签名。
    public static Object newCallbackInfo(String marker) {
        return new org.spongepowered.asm.mixin.injection.callback.CallbackInfo(marker, true);
    }

    public static Object newCallbackInfoReturnable(String marker) {
        return new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<>(marker, true);
    }

    /** 注入点用：创建 CallbackInfo 并立即记录，返回是否 cancel。 */
    public static boolean newCallbackInfoAndRecord(String marker) {
        return recordInfo(marker, newCallbackInfo(marker));
    }

    public static boolean newCallbackInfoAndRecordWithThis(String marker, Object target) {
        return recordCallInfo(marker, target, newCallbackInfo(marker));
    }

    public static boolean newCallbackInfoReturnableAndRecord(String marker) {
        return recordInfo(marker, newCallbackInfoReturnable(marker));
    }

    public static boolean newCallbackInfoReturnableAndRecordWithThis(String marker, Object target) {
        return recordCallInfo(marker, target, newCallbackInfoReturnable(marker));
    }

    /** 注入点用：创建 CallbackInfo 并连同原始参数一起记录。 */
    public static boolean recordCallInfoArgs(String marker, Object target, Object[] args) {
        return recordCallInfoArgs(marker, target, args, newCallbackInfo(marker));
    }

    private static final ThreadLocal<Object> INFO_OVERRIDE = new ThreadLocal<>();

    // 原始方法参数：HEAD 注入点把参数装箱成 Object[] 传进来，处理方法按
    // 自己的签名取用。用 ThreadLocal 是为了不改变 recordCall 的旧入口。
    private static final ThreadLocal<Object[]> ARGS_OVERRIDE = new ThreadLocal<>();

    // CallbackInfoReturnable.setReturnValue() 的值：注入点在 cancel 之后取走它。
    // 用 ThreadLocal 而不是返回值，是因为注入点的字节码只会拿到一个 boolean
    // （是否取消），返回值要按目标方法的返回类型单独拆箱。
    private static final ThreadLocal<Object> RETURN_VALUE = new ThreadLocal<>();

    public static void setReturnValue(Object value) {
        RETURN_VALUE.set(value);
    }

    private static Object takeReturnValue() {
        Object value = RETURN_VALUE.get();
        RETURN_VALUE.remove();
        return value;
    }

    public static Object takeReturnValueL() {
        return takeReturnValue();
    }

    public static int takeReturnValueI() {
        Object value = takeReturnValue();
        return value == null ? 0 : ((Number) value).intValue();
    }

    public static boolean takeReturnValueZ() {
        Object value = takeReturnValue();
        return value != null && (Boolean) value;
    }

    public static long takeReturnValueJ() {
        Object value = takeReturnValue();
        return value == null ? 0L : ((Number) value).longValue();
    }

    public static float takeReturnValueF() {
        Object value = takeReturnValue();
        return value == null ? 0F : ((Number) value).floatValue();
    }

    public static double takeReturnValueD() {
        Object value = takeReturnValue();
        return value == null ? 0D : ((Number) value).doubleValue();
    }

    public static boolean recordInfo(String marker, Object info) {
        // 持 TACZ 枪时把 Iris 的“手部 pass 已激活”伪装成 false，避免 TACZ 把
        // 自定义 hand_cutout 管线交给 Iris；Iris 没有该 program 的 attachment plan。
        if ("agent:iris-hand-active".equals(marker)) {
            if (!taczHoldsGun()) {
                return false;
            }
            try {
                setReturnValue(Boolean.FALSE);
                info.getClass().getMethod("cancel").invoke(info);
                return true;
            } catch (Throwable t) {
                System.out.println("[hook] iris hand guard failed: " + t);
                return false;
            }
        }
        // 无条件取消的 HEAD 注入：用来把宿主里的“只读守卫”变成空方法，
        // 例如 MappedRegistry.validateWrite 的 frozen 检查。
        if (marker.startsWith("agent:always-cancel")) {
            if (!ModLoader.isLateWindow()) {
                return false;
            }
            try {
                info.getClass().getMethod("cancel").invoke(info);
            } catch (Throwable ignored) {
                // 拿不到 cancel 就保持原行为，不把异常带进宿主。
            }
            return true;
        }
        // 没有 this 的 HEAD 注入也要把注入点 new 出来的桩对象交给处理方法，
        // 否则处理方法 cancel 的是另一个对象，注入点读不到取消状态。
        INFO_OVERRIDE.set(info);
        try {
            record(marker);
        } finally {
            INFO_OVERRIDE.remove();
        }
        return isCancelled(info);
    }

    /**
     * 在 ColorAttachmentPlan.Builder 构建 plan 之前补一个 hand_cutout 别名。
     * TACZ 的 illuminated_cutout_hand 被 Iris 匹配成 hand_cutout，但
     * Complementary 只登记了 hand / hand_translucent；共用同一组 targets
     * 就能让 getAttachmentPlan 和 ColorAttachmentPlan.program 都命中。
     */
    public static void irisAliasBuilder(String marker, Object builder) {
        if (!"agent:iris-hand-cutout-alias".equals(marker) || builder == null) {
            return;
        }
        try {
            java.lang.reflect.Field field = builder.getClass().getDeclaredField("requests");
            field.setAccessible(true);
            Object raw = field.get(builder);
            if (!(raw instanceof java.util.Map<?, ?>)) {
                return;
            }
            @SuppressWarnings("unchecked")
            java.util.Map<Object, Object> requests = (java.util.Map<Object, Object>) raw;
            if (requests.containsKey("hand_cutout")) {
                return;
            }
            Object targets = requests.get("hand");
            if (targets == null) {
                targets = requests.get("hand_translucent");
            }
            if (targets == null) {
                return;
            }
            requests.put("hand_cutout", targets);
            if (!irisAliasLogged) {
                irisAliasLogged = true;
                System.out.println("[hook] iris builder added hand_cutout alias");
            }
        } catch (Throwable t) {
            if (!irisAliasFailedLogged) {
                irisAliasFailedLogged = true;
                System.out.println("[hook] iris builder alias failed: " + t);
            }
        }
    }

    private static boolean irisAliasLogged;
    private static boolean irisAliasFailedLogged;

    /**
     * ShaderKey.getRenderPhases() 的 HEAD 钩子。TACZ 的 hand_cutout 管线
     * 会同时出现在 hand solid 和 hand translucent 两个阶段；Iris 原生
     * HAND_CUTOUT 只声明 OPAQUE，导致 ExtendedShader 没有 TRANSLUCENT
     * variant，第一人称持枪报 “world shader used in wrong phase”。
     */
    public static Object irisRenderPhases(Object shaderKey) {
        try {
            Object nameValue = shaderKey.getClass().getMethod("name").invoke(shaderKey);
            String name = String.valueOf(nameValue);
            if (!name.startsWith("HAND_CUTOUT")) {
                return null;
            }
            Class<?> phaseType = Class.forName("net.irisshaders.iris.targets.WorldRenderTargets$Phase");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object opaque = Enum.valueOf((Class<? extends Enum>) phaseType, "OPAQUE");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object translucent = Enum.valueOf((Class<? extends Enum>) phaseType, "TRANSLUCENT");
            if (!irisRenderPhasesLogged) {
                irisRenderPhasesLogged = true;
                System.out.println("[hook] iris render phases " + name + " += TRANSLUCENT");
            }
            return java.util.List.of(opaque, translucent);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean irisRenderPhasesLogged;

    /** 当前主手是否 TACZ 枪械（IGun）。不加载 TACZ 时安全返回 false。 */
    private static boolean taczHoldsGun() {
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft");
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            Object player = mcClass.getField("player").get(mc);
            if (player == null) {
                return false;
            }
            Object stack = player.getClass().getMethod("getMainHandItem").invoke(player);
            if (stack == null) {
                return false;
            }
            Class<?> stackClass = Class.forName("net.minecraft.world.item.ItemStack");
            if (Boolean.TRUE.equals(stackClass.getMethod("isEmpty").invoke(stack))) {
                return false;
            }
            Object item = stackClass.getMethod("getItem").invoke(stack);
            Class<?> igun = Class.forName("com.tacz.guns.api.item.IGun", false,
                    item.getClass().getClassLoader());
            return igun.isInstance(item);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static Object getDefaultAttributesRegistry() {        try {
            Class<?> c = Class.forName("net.minecraft.world.entity.ai.attributes.DefaultAttributes");
            java.lang.reflect.Field f = c.getDeclaredField("SUPPLIERS");
            f.setAccessible(true);
            Object cur = f.get(null);
            if (cur instanceof java.util.Map<?, ?> m
                    && !(cur instanceof java.util.HashMap)) {
                java.util.HashMap<Object, Object> copy = new java.util.HashMap<>(m);
                try {
                    f.set(null, copy);
                    System.out.println("[hook] DefaultAttributes.SUPPLIERS copied mutable size="
                            + copy.size());
                } catch (Throwable t) {
                    try {
                        Class<?> uc = Class.forName("sun.misc.Unsafe");
                        java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                        uf.setAccessible(true);
                        Object unsafe = uf.get(null);
                        Object base = uc.getMethod("staticFieldBase", java.lang.reflect.Field.class)
                                .invoke(unsafe, f);
                        long off = (Long) uc.getMethod("staticFieldOffset", java.lang.reflect.Field.class)
                                .invoke(unsafe, f);
                        uc.getMethod("putObject", Object.class, long.class, Object.class)
                                .invoke(unsafe, base, off, copy);
                        System.out.println("[hook] DefaultAttributes.SUPPLIERS unsafe-replaced size="
                                + copy.size());
                    } catch (Throwable t2) {
                        System.out.println("[hook] DefaultAttributes.SUPPLIERS set failed: "
                                + t + " / unsafe " + t2);
                    }
                }
                return copy;
            }
            return cur;
        } catch (Throwable t) {
            System.out.println("[hook] get DefaultAttributes.SUPPLIERS failed: " + t);
            return null;
        }
    }

    public static void logHolder(String marker, Object holder) {
        if (holder != null) {
            resolveHolder(holder);
        }
    }

    public static boolean recordCallInfo(String marker, Object target, Object info) {
        if (marker.startsWith("agent:resolve-holder")) {
            if (ModLoader.isLateWindow() && resolveHolder(target)) {
                try {
                    info.getClass().getMethod("cancel").invoke(info);
                } catch (Throwable ignored) {
                }
                return true;
            }
        }
        INFO_OVERRIDE.set(info);
        try {
            recordCall(marker, target);
        } finally {
            INFO_OVERRIDE.remove();
        }
        return isCancelled(info);
    }

    /**
     * HEAD 注入 + 原始方法参数 + CallbackInfo。target 可以为 null（处理方法
     * 没有目标对象参数时）；args 是已装箱的方法参数。
     */
    public static boolean recordCallInfoArgs(String marker, Object target,
                                              Object[] args, Object info) {
        // Iris 把 TACZ 的 illuminated_cutout_hand 匹配成 HAND_CUTOUT program，
        // 但 Complementary 的 attachment plan 里没有 HAND_CUTOUT 组。这里让
        // WorldRenderTargets 的 program 过滤器接受同 phase 的第一个 plan，
        // 避免 setPipeline 抛 "no attachment group for hand_cutout"。
        if ("agent:iris-plan-alias".equals(marker)) {
            try {
                String name = (String) args[0];
                if ("hand_cutout".equalsIgnoreCase(name)) {
                    Object plan = args[1];
                    Object names = plan.getClass().getMethod("programNames").invoke(plan);
                    System.out.println("[hook] iris plan alias hand_cutout -> " + names);
                    setReturnValue(Boolean.TRUE);
                    info.getClass().getMethod("cancel").invoke(info);
                    return true;
                }
            } catch (Throwable t) {
                System.out.println("[hook] iris plan alias failed: " + t);
            }
            return false;
        }
        // 没有 EntityRenderer 的自定义实体（TACZ 子弹等）直接跳过，
        // 否则 EntityRenderDispatcher.shouldRender 会对 null renderer 调方法。
        if ("agent:entity-renderer-guard".equals(marker)) {
            try {
                Object dispatcher = target;
                Object entity = args[0];
                Class<?> entityClass = Class.forName("net.minecraft.world.entity.Entity");
                Object renderer = dispatcher.getClass().getMethod("getRenderer", entityClass)
                        .invoke(dispatcher, entity);
                if (renderer == null) {
                    setReturnValue(Boolean.FALSE);
                    info.getClass().getMethod("cancel").invoke(info);
                    return true;
                }
            } catch (Throwable t) {
                System.out.println("[hook] entity renderer guard failed: " + t);
            }
            return false;
        }
        INFO_OVERRIDE.set(info);
        ARGS_OVERRIDE.set(args);
        try {
            recordCall(marker, target);
        } finally {
            INFO_OVERRIDE.remove();
            ARGS_OVERRIDE.remove();
        }
        return isCancelled(info);
    }

    /** RealMixinHook 取注入点装箱好的原始方法参数；没有就返回空数组。 */
    public static Object[] takeArgsOverride() {
        Object[] args = ARGS_OVERRIDE.get();
        ARGS_OVERRIDE.remove();
        return args == null ? new Object[0] : args;
    }

    /** RealMixinHook 取注入点创建的那个 CallbackInfo；没有就自己 new 一个。 */
    public static Object takeInfoOverride() {
        Object info = INFO_OVERRIDE.get();
        INFO_OVERRIDE.remove();
        return info;
    }

    private static boolean isCancelled(Object info) {
        if (info == null) {
            return false;
        }
        try {
            java.lang.reflect.Method m = info.getClass().getMethod("isCancelled");
            return Boolean.TRUE.equals(m.invoke(info));
        } catch (Throwable t) {
            System.out.println("[hook] CallbackInfo.isCancelled failed: " + t);
            return false;
        }
    }

    // ---- @Shadow 方法转发 ----------------------------------------------
    // 改写后的 mixin 方法只做一件事：把 this/参数交给 shadowInvoke。
    // 当前目标实例放在 ThreadLocal 里，作用域是"一次处理方法调用"，不跨线程。

    private static final ThreadLocal<Object> SHADOW_TARGET = new ThreadLocal<>();
    private static final java.util.Map<String, java.lang.reflect.Method> SHADOW_METHODS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 进入处理方法时记录当前目标实例，返回上一个（支持钩子嵌套）。 */
    public static Object swapShadowTarget(Object target) {
        Object previous = SHADOW_TARGET.get();
        if (target == null) {
            SHADOW_TARGET.remove();
        } else {
            SHADOW_TARGET.set(target);
        }
        return previous;
    }

    public static void restoreShadowTarget(Object previous) {
        if (previous == null) {
            SHADOW_TARGET.remove();
        } else {
            SHADOW_TARGET.set(previous);
        }
    }

    /**
     * @Shadow 方法的真实入口：找到当前目标实例上同名同描述符的方法并反射调用。
     * mixin 参数只用于错误信息，不参与查找 —— 影子方法属于目标，不属于 mixin 实例。
     */
    public static Object shadowInvoke(Object mixin, String name, String descriptor, Object[] args) {
        Object target = SHADOW_TARGET.get();
        if (target == null) {
            throw new IllegalStateException("@Shadow 方法 " + name + descriptor
                    + " 在处理方法作用域外被调用（拿不到目标实例）");
        }
        String key = target.getClass().getName() + "#" + name + descriptor;
        java.lang.reflect.Method m = SHADOW_METHODS.get(key);
        if (m == null) {
            m = findShadowMethod(target.getClass(), name, descriptor);
            if (m == null) {
                throw new NoSuchMethodError(target.getClass().getName() + "#" + name + descriptor);
            }
            m.setAccessible(true);
            SHADOW_METHODS.put(key, m);
        }
        try {
            return m.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("@Shadow 方法不可访问: " + name + descriptor, e);
        }
    }

    // ---- @Accessor：把私有静态字段读出来 ---------------------------------
    // 真正的 Mixin 会把 accessor 接口合并进目标类，因此 private 字段也能直接
    // getstatic。这里不合并类，只能反射读取；字段表按 owner#name 缓存。
    private static final java.util.Map<String, java.lang.reflect.Field> STATIC_FIELDS =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static Object getStaticField(String owner, String name) {
        String key = owner + "#" + name;
        java.lang.reflect.Field f = STATIC_FIELDS.get(key);
        if (f == null) {
            try {
                Class<?> c = Class.forName(owner.replace('/', '.'));
                f = c.getDeclaredField(name);
                f.setAccessible(true);
                STATIC_FIELDS.put(key, f);
            } catch (Throwable t) {
                throw new IllegalStateException("@Accessor " + owner + "#" + name + " 读取失败", t);
            }
        }
        try {
            return f.get(null);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("@Accessor " + owner + "#" + name + " 不可访问", e);
        }
    }

    /** @Invoker 接口默认方法的运行时入口：调用目标对象上的同名无参方法。 */
    public static Object invokeTarget(Object target, String methodName, String descriptor, Object[] args) {
        try {
            Class<?>[] parameterTypes = descriptorParameterTypes(descriptor);
            Class<?> c = target.getClass();
            java.lang.reflect.Method m = null;
            while (c != null) {
                try {
                    m = c.getDeclaredMethod(methodName, parameterTypes);
                    break;
                } catch (NoSuchMethodException ignored) {
                    c = c.getSuperclass();
                }
            }
            if (m == null) {
                throw new NoSuchMethodError(target.getClass().getName() + "#"
                        + methodName + descriptor);
            }
            m.setAccessible(true);
            return m.invoke(target, args == null ? new Object[0] : args);
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            throw new IllegalStateException("@Invoker " + methodName + " on "
                    + target.getClass().getName() + " failed: " + cause, cause);
        }
    }

    /** 静态 @Invoker：owner 由改写时写死，目标方法必须是 static。 */
    public static Object invokeTargetStatic(String owner, String methodName, String descriptor,
                                            Object[] args) {
        try {
            Class<?> c = Class.forName(owner.replace('/', '.'));
            Class<?>[] parameterTypes = descriptorParameterTypes(descriptor);
            java.lang.reflect.Method m;
            try {
                m = c.getDeclaredMethod(methodName, parameterTypes);
            } catch (NoSuchMethodException e) {
                Class<?> p = c.getSuperclass();
                m = null;
                while (p != null) {
                    try {
                        m = p.getDeclaredMethod(methodName, parameterTypes);
                        break;
                    } catch (NoSuchMethodException ignored) {
                        p = p.getSuperclass();
                    }
                }
                if (m == null) throw e;
            }
            m.setAccessible(true);
            return m.invoke(null, args == null ? new Object[0] : args);
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            throw new IllegalStateException("@Invoker static " + owner + "#" + methodName
                    + " failed: " + cause, cause);
        }
    }

    private static Class<?>[] descriptorParameterTypes(String descriptor) throws ClassNotFoundException {
        java.util.List<Class<?>> types = new java.util.ArrayList<>();
        int p = 1;
        while (descriptor.charAt(p) != ')') {
            char ch = descriptor.charAt(p);
            switch (ch) {
                case 'Z': types.add(boolean.class); p++; break;
                case 'B': types.add(byte.class); p++; break;
                case 'C': types.add(char.class); p++; break;
                case 'S': types.add(short.class); p++; break;
                case 'I': types.add(int.class); p++; break;
                case 'J': types.add(long.class); p++; break;
                case 'F': types.add(float.class); p++; break;
                case 'D': types.add(double.class); p++; break;
                case 'L': {
                    int end = descriptor.indexOf(';', p);
                    types.add(Class.forName(descriptor.substring(p + 1, end).replace('/', '.')));
                    p = end + 1;
                    break;
                }
                case '[': {
                    int end = p + 1;
                    while (descriptor.charAt(end) == '[') end++;
                    if (descriptor.charAt(end) == 'L') {
                        end = descriptor.indexOf(';', end) + 1;
                    } else {
                        end++;
                    }
                    types.add(Class.forName(descriptor.substring(p, end).replace('/', '.')));
                    p = end;
                    break;
                }
                default: throw new ClassNotFoundException("bad descriptor " + descriptor);
            }
        }
        return types.toArray(new Class<?>[0]);
    }

    /** 实例 @Accessor：owner 是目标类名，target 是调用它的对象。 */
    public static Object getInstanceField(Object target, String owner, String name) {
        try {
            Class<?> c = Class.forName(owner.replace('/', '.'));
            java.lang.reflect.Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (Throwable t) {
            throw new IllegalStateException("@Accessor " + owner + "#" + name + " 读取失败", t);
        }
    }

    /**
     * static @Shadow 方法的入口：目标类由改写时写死的内部名给出。
     * 优先用当前处理方法的目标实例的类加载器解析（模组类不是系统类），
     * 没有目标实例时给出明确错误，而不是静默返回 0。
     */
    public static Object shadowInvokeStatic(String targetClass, String name, String descriptor,
                                            Object[] args) {
        Object target = SHADOW_TARGET.get();
        String binaryName = targetClass.replace('/', '.');
        Class<?> owner = null;
        if (target != null && target.getClass().getName().equals(binaryName)) {
            owner = target.getClass();
        } else if (target != null) {
            try {
                owner = Class.forName(binaryName, true, target.getClass().getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new NoSuchMethodError(binaryName + "#" + name + descriptor);
            }
        } else {
            throw new IllegalStateException("@Shadow static 方法 " + name + descriptor
                    + " 在处理方法作用域外被调用（拿不到目标类加载器）");
        }
        String key = owner.getName() + "#static#" + name + descriptor;
        java.lang.reflect.Method m = SHADOW_METHODS.get(key);
        if (m == null) {
            m = findShadowMethod(owner, name, descriptor);
            if (m == null) {
                throw new NoSuchMethodError(owner.getName() + "#" + name + descriptor);
            }
            m.setAccessible(true);
            SHADOW_METHODS.put(key, m);
        }
        try {
            return m.invoke(null, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("@Shadow static 方法不可访问: " + name + descriptor, e);
        }
    }

    private static java.lang.reflect.Method findShadowMethod(Class<?> c, String name, String descriptor) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                if (m.getName().equals(name) && descriptorOf(m).equals(descriptor)) {
                    return m;
                }
            }
        }
        return null;
    }

    /** 由反射 Method 反推 JVM 描述符，用来精确匹配重载。 */
    private static String descriptorOf(java.lang.reflect.Method m) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) {
            sb.append(typeDescriptor(p));
        }
        sb.append(')').append(typeDescriptor(m.getReturnType()));
        return sb.toString();
    }

    private static String typeDescriptor(Class<?> c) {
        if (c.isArray()) {
            return c.getName().replace('.', '/');
        }
        if (c.isPrimitive()) {
            if (c == void.class) return "V";
            if (c == boolean.class) return "Z";
            if (c == byte.class) return "B";
            if (c == char.class) return "C";
            if (c == short.class) return "S";
            if (c == int.class) return "I";
            if (c == long.class) return "J";
            if (c == float.class) return "F";
            if (c == double.class) return "D";
        }
        return "L" + c.getName().replace('.', '/') + ";";
    }

    /**
     * 混加场景下 LocalPlayer 可能在服务器分配实体 ID 之前就被渲染。
     * 1.21+ 的 Entity.getId 对 id==0 直接抛 IllegalStateException；
     * 这里只在 LocalPlayer 的 id 仍为 0 时给一个负的临时 ID，
     * 后续 ClientboundAddEntityPacket.setId 会覆盖成真实 ID。
     */
    public static void ensureEntityId(Object entity) {
        if (entity == null) {
            return;
        }
        String cn = entity.getClass().getName();
        if (!cn.contains("LocalPlayer") && !cn.contains("RemotePlayer")) {
            return;
        }
        try {
            java.lang.reflect.Field f =
                    Class.forName("net.minecraft.world.entity.Entity").getDeclaredField("id");
            f.setAccessible(true);
            if (f.getInt(entity) == 0) {
                int synthetic = -((System.identityHashCode(entity) & 0x3fffffff) + 1);
                f.setInt(entity, synthetic);
                System.out.println("[hook] entity id synthesized " + synthetic
                        + " for " + cn);
            }
        } catch (Throwable t) {
            System.out.println("[hook] entity id guard failed: " + t);
        }
    }

    /**
     * 世界生成阶段会出现与注册表里不同实例的 BlockState（同名方块、同一个
     * Block，但状态对象没有进 BLOCK_STATE_REGISTRY）。序列化时 Block.getId
     * 会返回 -1，区块包发到客户端就 byIdOrThrow(-1) 断线。
     * 在 Block.getId 的 HEAD 调用这里，把缺失状态补进全局 IdMapper。
     */
    private static volatile Object lastState;
    private static volatile int lastStateId = -1;
    private static volatile Object blockStateRegistry;
    private static volatile java.lang.reflect.Method idMapperGetId;
    private static volatile java.lang.reflect.Method idMapperAddMapping;
    private static volatile java.lang.reflect.Method idMapperSize;

    public static void ensureBlockState(Object state) {
        if (state == null) {
            return;
        }
        if (state == lastState && lastStateId >= 0) {
            return;
        }
        try {
            if (blockStateRegistry == null) {
                Class<?> blockClass = Class.forName("net.minecraft.world.level.block.Block");
                blockStateRegistry = blockClass.getField("BLOCK_STATE_REGISTRY").get(null);
                Class<?> idMapper = Class.forName("net.minecraft.core.IdMapper");
                idMapperGetId = idMapper.getMethod("getId", Object.class);
                idMapperAddMapping = idMapper.getMethod("addMapping", Object.class, int.class);
                idMapperSize = idMapper.getMethod("size");
            }
            int id = (Integer) idMapperGetId.invoke(blockStateRegistry, state);
            if (id < 0) {
                int slot = (Integer) idMapperSize.invoke(blockStateRegistry);
                idMapperAddMapping.invoke(blockStateRegistry, state, slot);
                try {
                    state.getClass().getMethod("initCache").invoke(state);
                } catch (Throwable ignored) {
                }
                id = (Integer) idMapperGetId.invoke(blockStateRegistry, state);
                System.out.println("[agent] late block state registered: " + state
                        + " -> id=" + id);
            }
            lastState = state;
            lastStateId = id;
        } catch (Throwable t) {
            System.out.println("[agent] ensureBlockState failed: " + t);
        }
    }

}





