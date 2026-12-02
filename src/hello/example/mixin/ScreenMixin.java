package example.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

import java.util.Optional;

/**
 * 挂在 Minecraft#run 上的 mixin。
 *
 * 它没有参数也没有返回值 —— 注入序列只往方法头塞一条 "调这个静态方法"，
 * 栈净变化为 0，所以不需要碰局部变量，也不需要碰参数。
 *
 * run() 的第一条指令时：Minecraft 已经构造完、资源管理器 reload 过、
 * 注册表也 freeze 完了 —— 正好是查"资源包和标签页到底生效没有"的时刻。
 * 语言键是例外，见 LangMixin 的说明。
 */
public final class ScreenMixin {

    private ScreenMixin() {}

    public static void onScreen() {
        System.out.println("[hello] mixin fired: run() started");
        // 创造物品栏的标签贴图数组只有 7 项，原版又把 14 个列位占满；
        // 模组页落在 column 7 就会在 extractTabButton 里越界崩掉。
        // 这一步必须在**任何界面打开之前**做完，不能只在截图取证时做 ——
        // 否则普通玩家一按 E 打开创造物品栏，游戏就崩。
        try {
            TabShowcase.install();
        } catch (Throwable t) {
            System.out.println("[hello] tab strip install failed: " + t);
        }
        try {
            probeResources();
        } catch (Throwable t) {
            System.out.println("[hello] resource probe failed: " + t);
        }
        try {
            probeTab();
        } catch (Throwable t) {
            System.out.println("[hello] tab probe failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    private static void probeResources() {
        ResourceManager manager = Minecraft.getInstance().getResourceManager();
        System.out.println("[hello] texture  hello:textures/item/init_item.png -> "
                + exists(manager, "hello", "textures/item/init_item.png"));
        System.out.println("[hello] model    hello:models/item/init_item.json -> "
                + exists(manager, "hello", "models/item/init_item.json"));
        System.out.println("[hello] block    hello:blockstates/init_block.json -> "
                + exists(manager, "hello", "blockstates/init_block.json")
                + " / model " + exists(manager, "hello", "models/block/init_block.json")
                + " / texture " + exists(manager, "hello", "textures/block/init_block.png"));

        // 数据包（掉落表）走的是另一套仓库，标题界面不会建它。
        // 让 agent 侧造一个 SERVER_DATA 仓库自检，读得到掉落表就算这条路径通。
        try {
            Class<?> bridge = Class.forName("mcbridge.agent.ResourcePackBridge");
            bridge.getMethod("probeServerData").invoke(null);
        } catch (Throwable t) {
            System.out.println("[hello] datapack probe skipped: " + t);
        }

        // 注册层盘点：所有非 minecraft 命名空间的物品，就是四个模组交出来的全部内容。
        // 这里只读注册表键，不造 ItemStack —— 组件要到进世界才绑，见 README 结论二十二。
        java.util.List<String> fromMods = new java.util.ArrayList<>();
        for (java.util.Map.Entry<net.minecraft.resources.ResourceKey<net.minecraft.world.item.Item>,
                net.minecraft.world.item.Item> e : BuiltInRegistries.ITEM.entrySet()) {
            Identifier id = e.getKey().identifier();
            if (!"minecraft".equals(id.getNamespace())) {
                fromMods.add(id.toString());
            }
        }
        System.out.println("[hello] items from mods = " + fromMods.size() + " -> " + fromMods);
    }

    /**
     * 标签页内容是懒生成的，只有打开界面时才跑。这里手动跑一遍：
     * freeze 之后物品 holder 已经绑好，Output.accept 能正常造出 ItemStack；
     * 在 createContents 阶段做同样的事会撞 "Components not bound yet"。
     */
    @SuppressWarnings("unchecked")
    private static void probeTab() {
        CreativeModeTab tab = BuiltInRegistries.CREATIVE_MODE_TAB
                .getValue(Identifier.parse("hello:tab"));
        if (tab == null) {
            System.out.println("[hello] tab missing");
            return;
        }
        tab.buildContents(new CreativeModeTab.ItemDisplayParameters(
                FeatureFlagSet.of(), false, null));
        System.out.println("[hello] tab contents = " + tab.getDisplayItems().size() + " stack(s)");
        for (ItemStack stack : tab.getDisplayItems()) {
            System.out.println("[hello]   - " + BuiltInRegistries.ITEM.getKey(stack.getItem()));
        }
    }

    private static boolean exists(ResourceManager manager, String namespace, String path) {
        Identifier id = Identifier.fromNamespaceAndPath(namespace, path);
        Optional<Resource> found = manager.getResource(id);
        return found.isPresent();
    }
}
