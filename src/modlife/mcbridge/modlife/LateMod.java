package mcbridge.modlife;

import mcbridge.regbridge.FabricRegistry;
import mcbridge.regbridge.Identifier;
import mcbridge.shared.fabric.ModInitializer;

/**
 * onInitialize 里不注册，把动作留到之后。
 * 现实里这种写法很常见（注册推迟到某个事件回调），用来测"窗口关了还来注册"。
 */
public final class LateMod implements ModInitializer {

    public static Runnable lateAction;

    @Override
    public void onInitialize() {
        lateAction = () -> FabricRegistry.register(
                FabricRegistry.ITEMS, new Identifier("life", "too_late"), "item:too_late");
    }
}
