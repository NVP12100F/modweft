package net.neoforged.neoforge.client.event;

import com.mojang.datafixers.util.Either;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.ICancellableEvent;

import java.util.List;

/**
 * 工具提示收集事件的最小实现。
 *
 * <p>AppleSkin 的 {@code TooltipOverlayHandler.gatherTooltips} 以
 * {@code GatherComponents} 作为监听参数。ModWeft 目前不派发这个事件，
 * 但类必须能加载，方法签名必须能解析，否则监听器注册阶段就会
 * {@code NoClassDefFoundError}。
 */
public abstract class RenderTooltipEvent extends Event {
    protected final ItemStack itemStack;

    protected RenderTooltipEvent(ItemStack itemStack) {
        this.itemStack = itemStack;
    }

    public ItemStack getItemStack() {
        return itemStack;
    }

    public static class GatherComponents extends RenderTooltipEvent implements ICancellableEvent {
        private final int screenWidth;
        private final int screenHeight;
        private final List<Either<FormattedText, TooltipComponent>> tooltipElements;
        private int maxWidth;

        public GatherComponents(ItemStack itemStack, int screenWidth, int screenHeight,
                                List<Either<FormattedText, TooltipComponent>> tooltipElements,
                                int maxWidth) {
            super(itemStack);
            this.screenWidth = screenWidth;
            this.screenHeight = screenHeight;
            this.tooltipElements = tooltipElements;
            this.maxWidth = maxWidth;
        }

        public int getScreenWidth() {
            return screenWidth;
        }

        public int getScreenHeight() {
            return screenHeight;
        }

        public List<Either<FormattedText, TooltipComponent>> getTooltipElements() {
            return tooltipElements;
        }

        public int getMaxWidth() {
            return maxWidth;
        }

        public void setMaxWidth(int maxWidth) {
            this.maxWidth = maxWidth;
        }
    }
}
