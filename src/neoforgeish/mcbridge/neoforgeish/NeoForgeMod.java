package mcbridge.neoforgeish;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;

/**
 * NeoForge 清单格式的示例模组。
 *
 * NeoForge 1.21 起把清单位置从 META-INF/mods.toml 改成了
 * META-INF/neoforge.mods.toml —— 加载器两种都认，所以这个 jar
 * 除了文件名之外和 forgeish 没有任何区别，走的还是同一条 loadForgeJar。
 */
public final class NeoForgeMod {

    public static Item emeraldItem;

    private NeoForgeMod() {}

    public static void onInitialize() {
        System.out.println("[neoforgeish] onInitialize reached (neoforge.mods.toml)");
        Identifier id = Identifier.parse("neoforgeish:emerald_item");
        ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
        Item.Properties props = new Item.Properties().setId(key);
        emeraldItem = new Item(props);
        Registry.register(BuiltInRegistries.ITEM, key, emeraldItem);
        System.out.println("[neoforgeish] registered -> " + id
                + " containsKey? " + BuiltInRegistries.ITEM.containsKey(id));
    }
}
