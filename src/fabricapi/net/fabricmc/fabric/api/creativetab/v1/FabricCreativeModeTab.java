package net.fabricmc.fabric.api.creativetab.v1;

import net.minecraft.world.item.CreativeModeTab;

/**
 * Fabric API 的最小桩：只做社区模组实际用到的那一个入口。
 *
 * 真 Fabric 里 builder() 会记住"这个 Tab 属于哪个 mod"，方便后续排序/归属；
 * 我们的宿主直接复用原版 Builder，归属信息暂时不参与逻辑。
 */
public final class FabricCreativeModeTab {

    private FabricCreativeModeTab() {}

    public static CreativeModeTab.Builder builder() {
        // 26.3 原版 TOP 行占用 0..6（建筑/染色/自然/功能/红石/热键栏/搜索），
        // BOTTOM 行也占用 0..6。7 是第一个空的 TOP 槽位；多个 mod 同时抢 7
        // 仍会 duplicate，后续应改成从注册表里找空位。
        return CreativeModeTab.builder(CreativeModeTab.Row.TOP, 7);
    }
}
