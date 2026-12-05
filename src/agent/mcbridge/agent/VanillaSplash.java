package mcbridge.agent;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Base64;
import java.util.function.Supplier;

/**
 * 把 ModWeft 的字标直接画进原版 LoadingOverlay。
 *
 * <p>原版在资源重载完成前还没有可用的 Font，直接 text() 只会得到一排缺字方块。
 * 所以这里用原版 ascii.png 里同一套 8x8 字模，预生成 "ModWeft" 小图，
 * 再注册成动态纹理贴上去；字形和原版完全一致。</p>
 */
public final class VanillaSplash {
    private static final String WORDMARK_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAACoAAAAJCAYAAABE+77DAAAAAXNSR0IArs4c6QAAAARnQU1BAACxjwv8YQUAAAAJcEhZcwAADsMAAA7DAcdvqGQAAAB6SURBVDhP7Y5BDoAwCAT7/09jPNBsJgs0xmP3ojsM4oqIWBL2Kelzj73K69Fl31CPWamJ7jrepXIs5yGV8se5qIxPdehXrOLJ9sD1E64fPPHZOctYTjgdmLh7MtxlLCfM/oVX7+prqpnlhNrzoHM4c07n02G62c0feQArQYKMucVcKwAAAABJRU5ErkJggg==";
    private static final int IMAGE_WIDTH = 42;
    private static final int IMAGE_HEIGHT = 9;
    private static final int SCALE = 2;

    private static volatile boolean disabled;
    private static volatile boolean announced;
    private static Object wordmarkId;
    private static Object pipeline;
    private static Method blitMethod;
    private static Method guiWidthMethod;
    private static Method guiHeightMethod;
    private static Method millisMethod;
    private static Field fadeOutStartField;
    private static Object loadingOverlay;

    private VanillaSplash() {}

    public static void bind(Object overlay) {
        loadingOverlay = overlay;
    }

    public static void render(Object graphics) {
        if (disabled || graphics == null || loadingOverlay == null) {
            return;
        }
        if (!Boolean.parseBoolean(System.getProperty("mcbridge.vanillaSplash", "true"))) {
            return;
        }
        try {
            prepare(graphics);
            int alpha = fadeAlpha();
            if (alpha < 8) {
                return;
            }
            int w = (Integer) guiWidthMethod.invoke(graphics);
            int h = (Integer) guiHeightMethod.invoke(graphics);
            int drawW = IMAGE_WIDTH * SCALE;
            int drawH = IMAGE_HEIGHT * SCALE;
            int x = (w - drawW) / 2;
            int y = (int) (h * 0.72f) - drawH / 2;
            int color = (alpha << 24) | 0xFFFFFF;
            // blit 的 textureWidth/Height 同时是 UV 的分母：传 42/9 会让 84x18
            // 的目标区域重复采样 2x2；传 drawW/drawH 才正好把整张字标铺一次。
            blitMethod.invoke(graphics, pipeline, wordmarkId, x, y,
                    0f, 0f, drawW, drawH, drawW, drawH, color);
            if (!announced) {
                announced = true;
                System.out.println("[splash] drawing ModWeft wordmark in vanilla loading overlay "
                        + w + "x" + h);
            }
        } catch (Throwable t) {
            disabled = true;
            System.out.println("[splash] vanilla overlay wordmark disabled: " + t);
        }
    }

    private static void prepare(Object graphics) throws Exception {
        if (blitMethod != null) {
            return;
        }
        synchronized (VanillaSplash.class) {
            if (blitMethod != null) {
                return;
            }
            ClassLoader loader = ClassLoader.getSystemClassLoader();
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", false, loader);
            Class<?> idClass = Class.forName("net.minecraft.resources.Identifier", false, loader);
            Class<?> imageClass = Class.forName("com.mojang.blaze3d.platform.NativeImage", false, loader);
            Class<?> textureClass = Class.forName("net.minecraft.client.renderer.texture.AbstractTexture", false, loader);
            Class<?> dynamicClass = Class.forName("net.minecraft.client.renderer.texture.DynamicTexture", false, loader);
            Class<?> pipelineClass = Class.forName("com.mojang.renderpearl.api.pipeline.RenderPipeline", false, loader);
            Class<?> pipelinesClass = Class.forName("net.minecraft.client.renderer.RenderPipelines", false, loader);
            Class<?> utilClass = Class.forName("net.minecraft.util.Util", false, loader);

            Object mc = mcClass.getMethod("getInstance").invoke(null);
            Object textureManager = mcClass.getMethod("getTextureManager").invoke(mc);

            byte[] png = Base64.getDecoder().decode(WORDMARK_PNG);
            Object image = imageClass.getMethod("read", byte[].class).invoke(null, (Object) png);
            Constructor<?> ctor = dynamicClass.getConstructor(Supplier.class, imageClass);
            Object texture = ctor.newInstance(new Supplier<String>() {
                @Override
                public String get() {
                    return "modweft/early_wordmark";
                }
            }, image);
            // 像素字必须最近邻采样，否则 2 倍放大后边缘会糊。
            try {
                textureClass.getMethod("setFilter", boolean.class, boolean.class)
                        .invoke(texture, false, false);
            } catch (Throwable ignored) {
            }
            wordmarkId = idClass.getMethod("fromNamespaceAndPath", String.class, String.class)
                    .invoke(null, "modweft", "early_wordmark");
            textureManager.getClass().getMethod("register", idClass, textureClass)
                    .invoke(textureManager, wordmarkId, texture);

            pipeline = pipelinesClass.getField("GUI_TEXTURED").get(null);
            blitMethod = graphics.getClass().getMethod("blit", pipelineClass, idClass,
                    int.class, int.class, float.class, float.class,
                    int.class, int.class, int.class, int.class, int.class);
            guiWidthMethod = graphics.getClass().getMethod("guiWidth");
            guiHeightMethod = graphics.getClass().getMethod("guiHeight");
            millisMethod = utilClass.getMethod("getMillis");
            try {
                fadeOutStartField = loadingOverlay.getClass().getDeclaredField("fadeOutStart");
                fadeOutStartField.setAccessible(true);
            } catch (Throwable ignored) {
                fadeOutStartField = null;
            }
        }
    }

    private static int fadeAlpha() {
        if (fadeOutStartField == null) {
            return 255;
        }
        try {
            long start = fadeOutStartField.getLong(loadingOverlay);
            if (start <= 0L) {
                return 255;
            }
            long now = (Long) millisMethod.invoke(null);
            float fade = 1f - (now - start) / 1000f;
            fade = Math.max(0f, Math.min(1f, fade));
            return (int) (fade * 255f);
        } catch (Throwable ignored) {
            return 255;
        }
    }
}
