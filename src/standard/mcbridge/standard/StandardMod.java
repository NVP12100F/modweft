package mcbridge.standard;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;

/**
 * 用标准 Fabric 写法写的模组：实现 ModInitializer，而不是往元数据里写字符串入口。
 *
 * 它引用了两个 net.fabricmc 类，所以只有在桩类能被看见时它才加载得起来 ——
 * 这正好用来验证桩有没有真的挂到 bootstrap。
 *
 * 现在它还要证明一件事：标准写法的模组拿到的 Registry，
 * 和加载器自己注入的那个窗口是同一张表 —— 也就是真注册，不是排队。
 */
public class StandardMod implements ModInitializer {

    @Override
    public void onInitialize() {
        FabricLoader loader = FabricLoader.getInstance();
        System.out.println("[standard] onInitialize reached");
        System.out.println("[standard] loader sees " + loader.getModCount() + " mod(s)");
        System.out.println("[standard] is hello loaded? " + loader.isModLoaded("hello"));
        System.out.println("[standard] is standard loaded? " + loader.isModLoaded("standard"));
        System.out.println("[standard] is nobody loaded? " + loader.isModLoaded("nobody"));

        try {
            Identifier id = Identifier.parse("standard:star_item");
            ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
            Item item = new Item(new Item.Properties().setId(key));
            Registry.register(BuiltInRegistries.ITEM, key, item);
            System.out.println("[standard] registered -> " + item);
            System.out.println("[standard] containsKey? "
                    + BuiltInRegistries.ITEM.containsKey(id));
        } catch (Throwable t) {
            System.out.println("[standard] register failed: " + t);
            t.printStackTrace();
        }
    }
}
