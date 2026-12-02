package mcbridge.modlife;

import mcbridge.regbridge.FabricRegistry;
import mcbridge.regbridge.Identifier;
import mcbridge.shared.fabric.ModInitializer;

/**
 * 一个典型的 Fabric 模组：在 onInitialize 里直接注册两个方块。
 * 它以为注册是立即生效的 —— 而且它拿到了 register 的返回值，看起来一切正常。
 */
public final class BlockMod implements ModInitializer {

    public static Object returned;
    public static Object immediateLookup;

    @Override
    public void onInitialize() {
        returned = FabricRegistry.register(
                FabricRegistry.BLOCKS, new Identifier("life", "stone_bricks"), "block:stone_bricks");
        FabricRegistry.register(
                FabricRegistry.BLOCKS, new Identifier("life", "mossy_bricks"), "block:mossy_bricks");

        // 刚注册完就查：真 Fabric 里这一步应该查得到
        immediateLookup = FabricRegistry.get(
                FabricRegistry.BLOCKS, new Identifier("life", "stone_bricks"));
    }
}
