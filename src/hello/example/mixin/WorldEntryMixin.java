package example.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * 挂在 TitleScreen#init 的尾部：标题界面一建好，就自己开一个测试世界。
 *
 * 为什么不用 --quickPlaySingleplayer：26.3 的 Main 里它是 jopt-simple 的
 * 可选参数，两种写法都试过、variant 也确实变成了 SINGLE_PLAYER，但
 * addInitialScreens 那条分支在本机就是没进世界（去掉 agent、纯原版也一样）。
 * 与其猜它的门槛，不如直接调 WorldOpenFlows —— QuickPlay 内部走的是同一个入口。
 *
 * 为什么是 createFreshLevel 不是 openWorld：openWorld 打开已有存档时会先问
 * "要不要备份"，那个确认框会把流程停在那儿（线程栈里渲染线程只是在正常出帧，
 * 说明它就在等一次点击）。新建世界没有这一步。
 */
public final class WorldEntryMixin {

    private static final String TEST_WORLD = "bridge-world";
    private static boolean entered;

    private WorldEntryMixin() {}

    public static void onTitleScreenInit() {
        // 默认不进世界：验收脚本只等到主菜单，进世界要多花半分钟还会写存档。
        // 需要验数据包/掉落表时用 -Dmcbridge.openworld=1 打开。
        if (!"1".equals(System.getProperty("mcbridge.openworld", ""))) {
            return;
        }
        if (entered) {
            return;
        }
        entered = true;
        try {
            Minecraft mc = Minecraft.getInstance();
            boolean sodiumTest = "1".equals(System.getProperty("mcbridge.sodium.test", ""));
            boolean normalWorld = "1".equals(System.getProperty("mcbridge.normalworld", ""));
            boolean tfWorld = "1".equals(System.getProperty("mcbridge.tfworld", ""));
            boolean lowRender = "1".equals(System.getProperty("mcbridge.lowrender", ""));
            if (lowRender || sodiumTest) {
                try {
                    mc.options.renderDistance().set(4);
                    mc.options.simulationDistance().set(5);
                    System.out.println("[hello] render/simulation distance -> 4/5");
                } catch (Throwable t) {
                    System.out.println("[hello] low render failed: " + t);
                }
            }
            if (sodiumTest) {
                try {
                    // 测试用：Sodium 首次构建 16 个 chunk 半径太慢，降到 8 先看正确性。
                    mc.options.renderDistance().set(8);
                } catch (Throwable ignored) {
                }
            }
            if ("1".equals(System.getProperty("mcbridge.reloadworld", ""))) {
                System.out.println("[hello] reloading existing bridge-normal-world");
                mc.createWorldOpenFlows().openWorld("bridge-normal-world", () -> {});
                System.out.println("[hello] openWorld returned, screen=" + mc.gui.screen());
                Thread t = new Thread(() -> {
                    for (int i = 0; i < 12; i++) {
                        try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                        Object screen = mc.gui.screen();
                        System.out.println("[hello] reload screen[" + i + "]=" + screen);
                        if (screen != null && screen.getClass().getName().endsWith("BackupConfirmScreen")) {
                            try {
                                java.lang.reflect.Field f = screen.getClass().getDeclaredField("onProceed");
                                f.setAccessible(true);
                                Object listener = f.get(screen);
                                java.lang.reflect.Method m = Class.forName(
                                        "net.minecraft.client.gui.screens.BackupConfirmScreen$Listener")
                                        .getMethod("proceed", boolean.class, boolean.class);
                                m.invoke(listener, false, false);
                                System.out.println("[hello] auto-proceeded backup screen (no backup)");
                            } catch (Throwable e) {
                                System.out.println("[hello] auto-proceed failed: " + e);
                            }
                        }
                    }
                }, "mcbridge-reload-watch");
                t.setDaemon(true);
                t.start();
                return;
            }
            LevelSettings settings = new LevelSettings("Bridge Test", GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                    true, WorldDataConfiguration.DEFAULT);
            String worldName = tfWorld ? "bridge-normal-world"
                    : sodiumTest ? "bridge-sodium-world"
                    : normalWorld ? "bridge-normal-world" : TEST_WORLD;
            System.out.println("[hello] title screen ready -> creating '" + worldName + "'");
            if (sodiumTest || normalWorld || tfWorld) {
                mc.createWorldOpenFlows().createFreshLevel(worldName, settings,
                        WorldOptions.defaultWithRandomSeed(),
                        WorldPresets::createNormalWorldDimensions, null);
            } else {
                mc.createWorldOpenFlows().createFreshLevel(worldName, settings,
                        WorldOptions.defaultWithRandomSeed(),
                        WorldPresets::createTestWorldDimensions, null);
            }
        } catch (Throwable t) {
            System.out.println("[hello] open world failed: " + t);
            t.printStackTrace();
        }
    }
}
