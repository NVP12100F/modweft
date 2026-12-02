package mcbridge.forgeish;

import net.minecraft.ChatFormatting;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraftforge.fml.common.Mod;

/**
 * 一个带 Forge / NeoForge 元数据的模组。
 *
 * 它和 hello 的唯一区别在 jar 结构：这个模块里是 META-INF/mods.toml，
 * 那个模块里是 fabric.mod.json。同一套加载器两个都吃。
 *
 * 现在它也要真往注册表里写点东西 —— 光"能加载"不够，
 * 得证明走 mods.toml 这条路进来，拿到的 Registry 和 Fabric 那边是同一个。
 */
@Mod("forgeish")
public final class ForgeMod {

    /**
     * 真 Forge 找到这个类靠的是 @Mod("forgeish")，不是清单里的哪个字段。
     * 构造器就是 Forge 侧的初始化入口，所以这里直接把它接到原来的 onInitialize。
     */
    public ForgeMod() {
        onInitialize();
    }

    public static void onInitialize() {
        System.out.println("[forgeish] onInitialize reached");
        System.out.println("[forgeish] GOLD = " + ChatFormatting.GOLD);
        System.out.println("[forgeish] BOLD = " + ChatFormatting.BOLD);

        try {
            Identifier id = Identifier.parse("forgeish:gold_item");
            ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
            Item item = new Item(new Item.Properties().setId(key));
            Registry.register(BuiltInRegistries.ITEM, key, item);
            System.out.println("[forgeish] registered -> " + item);
            System.out.println("[forgeish] containsKey? "
                    + BuiltInRegistries.ITEM.containsKey(id));
        } catch (Throwable t) {
            System.out.println("[forgeish] register failed: " + t);
            t.printStackTrace();
        }
    }
}
