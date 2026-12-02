package example.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * GUI 层取证：打开创造模式物品栏，选中加载器注册的 "Bridge Mods" 页，截图。
 *
 * 26.3 原版 GUI 有个结构性限制：两行标签页各 7 个列位，原版已经全占满
 * （每行 5 个内容页 + 2 个固定页）。模组页只能落在 column 7，
 * 而 CreativeModeInventoryScreen 的四张标签贴图数组长度是 7，
 * extractTabButton 里又是 Mth.clamp(column, 0, arraylength) 取下标 ——
 * clamp 的上界应该是 length-1，写成了 length，于是 column 7 会越界崩溃。
 *
 * 加载器的做法：把四张数组各扩到 9 项（新增项复用最后一张贴图），
 * 让模组页有合法的贴图下标。这是"加载器替原版补上没给模组留的位置"，
 * 不是把列位改小去骗校验。
 */
public final class TabShowcase {

    private TabShowcase() {}

    /** 把四张标签贴图数组从 7 项扩到 9 项。静态 final 数组用 VarHandle 换引用。 */
    public static void install() {
        String[] names = {
                "UNSELECTED_TOP_TABS", "SELECTED_TOP_TABS",
                "UNSELECTED_BOTTOM_TABS", "SELECTED_BOTTOM_TABS"
        };
        Class<?> cls;
        try {
            cls = Class.forName("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen");
        } catch (Throwable t) {
            System.out.println("[hello] tab strip: class not found: " + t);
            return;
        }
        MethodHandles.Lookup lookup;
        try {
            lookup = MethodHandles.privateLookupIn(cls, MethodHandles.lookup());
        } catch (Throwable t) {
            System.out.println("[hello] tab strip: privateLookupIn failed: " + t);
            return;
        }
        for (String name : names) {
            try {
                VarHandle handle = lookup.findStaticVarHandle(cls, name, Identifier[].class);
                Identifier[] old = (Identifier[]) handle.get();
                if (old.length >= 9) {
                    System.out.println("[hello] tab strip " + name + " already " + old.length);
                    continue;
                }
                Identifier[] grown = new Identifier[9];
                for (int i = 0; i < grown.length; i++) {
                    grown[i] = old[Math.min(i, old.length - 1)];
                }
                handle.set(grown);
                System.out.println("[hello] tab strip " + name + " -> " + grown.length);
            } catch (Throwable t) {
                // VarHandle 写 final 字段在 JDK 26 上直接 UnsupportedOperationException，
                // 反射也不行（"Can not set static final"）。只剩 Unsafe 这一条路：
                // 静态 final 数组换引用不涉及常量折叠，Unsafe 换个槽位就行。
                try {
                    Field f = cls.getDeclaredField(name);
                    f.setAccessible(true);
                    Identifier[] old = (Identifier[]) f.get(null);
                    Identifier[] grown = new Identifier[9];
                    for (int i = 0; i < grown.length; i++) {
                        grown[i] = old[Math.min(i, old.length - 1)];
                    }
                    setStaticFinal(cls, f, grown);
                    System.out.println("[hello] tab strip " + name + " -> " + grown.length + " (unsafe)");
                } catch (Throwable t2) {
                    System.out.println("[hello] tab strip " + name + " failed: " + t + " / " + t2);
                }
            }
        }
    }

    /** 用 sun.misc.Unsafe 换掉静态 final 字段的引用。 */
    private static void setStaticFinal(Class<?> cls, Field field, Object value) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method base = unsafeClass.getMethod("staticFieldBase", Field.class);
        Method offset = unsafeClass.getMethod("staticFieldOffset", Field.class);
        Method put = unsafeClass.getMethod("putObject", Object.class, long.class, Object.class);
        Object fieldBase = base.invoke(unsafe, field);
        long fieldOffset = (Long) offset.invoke(unsafe, field);
        put.invoke(unsafe, fieldBase, fieldOffset, value);
    }

    public static void run(Minecraft mc, CreativeModeTab tab) {
        mc.execute(() -> {
            try {
                if (tab == null) {
                    System.out.println("[hello] tab showcase skipped: tab is null");
                    return;
                }
                // 验收社区模组时，按 id 选它自己的页，而不是永远看 Bridge Mods。
                CreativeModeTab selected = tab;
                String want = System.getProperty("mcbridge.tab");
                if (want != null && !want.isBlank()) {
                    CreativeModeTab picked = BuiltInRegistries.CREATIVE_MODE_TAB
                            .getValue(Identifier.parse(want));
                    if (picked != null) {
                        selected = picked;
                        System.out.println("[hello] tab showcase target -> " + want);
                    } else {
                        System.out.println("[hello] tab showcase target missing -> " + want);
                    }
                }
                final CreativeModeTab shownTab = selected;
                install();

                FeatureFlagSet flags = net.minecraft.world.flag.FeatureFlags.VANILLA_SET;
                CreativeModeInventoryScreen screen = new CreativeModeInventoryScreen(
                        mc.player, flags, true);
                mc.setScreenAndShow(screen);

                Method selectTab = CreativeModeInventoryScreen.class
                        .getDeclaredMethod("selectTab", CreativeModeTab.class);
                selectTab.setAccessible(true);
                selectTab.invoke(screen, shownTab);

                System.out.println("[hello] tab showcase opened -> title '"
                        + shownTab.getDisplayName().getString() + "' items=" + shownTab.getDisplayItems().size());
                // 客户端这一侧再点一遍：界面拿到的是不是 6 个带中文名的 Stack。
                for (net.minecraft.world.item.ItemStack stack : shownTab.getDisplayItems()) {
                    System.out.println("[client] tab stack -> " + stack.getItem()
                            + " '" + stack.getHoverName().getString() + "'");
                }

                Thread shot = new Thread(() -> {
                    try {
                        Thread.sleep(1800);
                        mc.execute(() -> {
                            Screenshot.grab(mc, false);
                            System.out.println("[hello] tab showcase screenshot taken");
                            mc.execute(() -> mc.setScreenAndShow(null));
                        });
                    } catch (Throwable t) {
                        System.out.println("[hello] tab showcase shot failed: " + t);
                    }
                }, "mcbridge-tab-shot");
                shot.setDaemon(true);
                shot.start();
            } catch (Throwable t) {
                System.out.println("[hello] tab showcase failed: " + t);
                t.printStackTrace();
            }
        });
    }
}

