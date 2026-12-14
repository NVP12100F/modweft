package mcbridge.capneo;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.capabilities.ItemCapability;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

/**
 * 能力系统探针。
 *
 * 注册窗口跑在注册表 bootstrap 里，那时物品组件还没绑定，new ItemStack(...) 会抛
 * "Components not bound yet"，所以这里不构造堆，只验证三件事：
 * 事件真的派发了、provider 真的落到了这张能力的表里、ItemStack 上真的能解析到
 * getCapability 方法（反射查继承来的 default 方法）。
 */
@EventBusSubscriber(modid = "capneo")
public final class CapNeoMod {
    public static final ItemCapability<String, Void> TEST_CAP =
            ItemCapability.createVoid(Identifier.fromNamespaceAndPath("capneo", "test"), String.class);

    public CapNeoMod() {
    }

    /** toml 里的 entrypoint，占位用。 */
    public static void onInitialize() {
        System.out.println("[capneo] entrypoint");
    }

    @SubscribeEvent
    public static void onRegisterCapabilities(RegisterCapabilitiesEvent event) {
        event.registerItem(TEST_CAP, (stack, context) -> "capneo-hit", Items.STICK);
        System.out.println("[capneo] registered item capability provider for minecraft:stick");

        boolean stickRegistered = event.isItemRegistered(TEST_CAP, Items.STICK);
        boolean dirtRegistered = event.isItemRegistered(TEST_CAP, Items.DIRT);
        boolean resolved;
        try {
            java.lang.reflect.Method m = ItemStack.class.getMethod(
                    "getCapability", ItemCapability.class, Object.class);
            resolved = m != null;
        } catch (Throwable t) {
            resolved = false;
        }
        System.out.println("[capneo] stick registered = " + stickRegistered);
        System.out.println("[capneo] dirt registered  = " + dirtRegistered);
        System.out.println("[capneo] ItemStack.getCapability resolved = " + resolved);
        System.out.println("[capneo] result = "
                + (stickRegistered && !dirtRegistered && resolved ? "PASS" : "FAIL"));
    }
}
