package mcbridge.modlife;

import mcbridge.regbridge.FabricRegistry;
import mcbridge.regbridge.Identifier;
import mcbridge.shared.fabric.ModInitializer;

/** 第二个 Fabric 模组，故意和 BlockMod 抢同一个 ID —— 宿主不允许这种事。 */
public final class ItemMod implements ModInitializer {

    @Override
    public void onInitialize() {
        FabricRegistry.register(
                FabricRegistry.BLOCKS, new Identifier("life", "stone_bricks"),
                "block:stone_bricks_again");
        FabricRegistry.register(
                FabricRegistry.ITEMS, new Identifier("life", "diamond_chisel"),
                "item:diamond_chisel");
    }
}
