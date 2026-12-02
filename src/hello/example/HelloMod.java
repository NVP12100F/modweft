package example;

import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;

/**
 * 一个最小的 Fabric 模组，写法是标准的：entrypoint 里直接调 Registry.register。
 *
 * 关键在时机。加载器不再在 Main.main 里调 onInitialize ——
 * 那时注册表还没 bootstrap，register 必然抛 Not bootstrapped。
 * 现在它被推迟到 BuiltInRegistries.bootStrap() 的第一条指令：
 * 注册表已建好、还没 freeze，所以下面这几行是真能生效的。
 *
 * 创造模式标签页不在这里注册。它在 BuiltInRegistries.bootStrap() 里排得更靠后：
 *   createContents()  → 原版所有 tab 在这一步才进 CREATIVE_MODE_TAB
 *   freeze()          → 全部冻住
 * 所以 tab 要挂 createContents() 的尾巴，见 BootstrapMixin.afterRegistryContents。
 */
public final class HelloMod {

    /** 给 mixin 留的把手：创造模式标签页要引用这个物品。 */
    public static Item initItem;

    private HelloMod() {}

    public static void onInitialize() {
        System.out.println("[hello] onInitialize reached");
        System.out.println("[hello] ChatFormatting.RED = " + ChatFormatting.RED);
        System.out.println("[hello] getByCode('c') = " + ChatFormatting.getByCode('c'));
        System.out.println("[hello] max heap = "
                + (Runtime.getRuntime().maxMemory() >> 20) + " MB");

        // 标准写法：模组自己注册，不经过加载器的任何代理。
        try {
            Identifier id = Identifier.parse("hello:init_item");
            ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
            Item item = new Item(new Item.Properties().setId(key));
            Registry.register(BuiltInRegistries.ITEM, key, item);
            initItem = item;
            System.out.println("[hello] onInitialize registered -> " + item);
            System.out.println("[hello] onInitialize containsKey? "
                    + BuiltInRegistries.ITEM.containsKey(id));
        } catch (Throwable t) {
            System.out.println("[hello] onInitialize register failed: " + t);
            t.printStackTrace();
        }
    }
}
