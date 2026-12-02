package example.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.server.packs.PackResources;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 挂在 MinecraftServer#loadLevel 的尾部：世界已经建好、数据包已经加载完。
 *
 * 这里要证的正是标题界面证不了的三件事：
 *   1. 数据包真的进了这个世界（服务器的资源栈里能看到 mcbridge_mods_data）
 *   2. 掉落表真的注册进了 LOOT_TABLE 注册表（方块挖掉才有东西掉）
 *   3. ItemStack 的组件已经绑定（能 new ItemStack、能拿到显示名）
 *      —— 标题界面那会儿这两样都还没绑，probeTab 只能是 NPE。
 */
public final class ServerMixin {

    private ServerMixin() {}

    public static void afterLevelLoaded() {
        try {
            Minecraft mc = Minecraft.getInstance();
            var server = mc.getSingleplayerServer();
            if (server == null) {
                System.out.println("[hello] server level loaded but no integrated server");
                return;
            }
            System.out.println("[hello] world loaded -> "
                    + server.getWorldData().getLevelName()
                    + " (" + server.getClass().getSimpleName() + ")");

            // 加载器没有派发 Fabric CommandRegistrationCallback，TF 的
            // /twilightforest 根命令没有进 Brigadier 树。服务器建好后手动补注册，
            // 至少让运行时命令可用（数据包函数另有兼容处理）。
            try {
                Class<?> tfCmd = Class.forName("twilightforest.command.TFCommand");
                Class<?> beanContext = Class.forName("twilightforest.beanification.BeanContext");
                Object inst = beanContext.getMethod("inject", Class.class).invoke(null, tfCmd);
                Object buildContext = net.minecraft.commands.Commands
                        .createValidationContext(server.registryAccess());
                tfCmd.getMethod("register",
                                com.mojang.brigadier.CommandDispatcher.class,
                                net.minecraft.commands.CommandBuildContext.class)
                        .invoke(inst, server.getCommands().getDispatcher(), buildContext);
                System.out.println("[hello] TF /twilightforest command root registered");
            } catch (Throwable t) {
                Throwable c = t;
                if (t instanceof java.lang.reflect.InvocationTargetException
                        && t.getCause() != null) {
                    c = t.getCause();
                }
                System.out.println("[hello] TF command registration skipped: " + c);
                c.printStackTrace(System.out);
            }

            // TF 的 WorldUtil 用 Fabric ServerLifecycleEvents.SERVER_STARTING 缓存 server。
            // 我们的加载器还没有派发服务器生命周期事件，这里直接补上缓存，
            // 否则暮色森林维度生成区块时 getOverworldSeed() 会拿不到 server。
            try {
                Class<?> wu = Class.forName("twilightforest.util.WorldUtil");
                java.lang.reflect.Field f = wu.getDeclaredField("currentServer");
                f.setAccessible(true);
                f.set(null, server);
                System.out.println("[hello] TF WorldUtil.currentServer set");
            } catch (Throwable t) {
                System.out.println("[hello] TF WorldUtil server hook skipped: " + t);
            }

            // 视觉取证先排上：后面读数据包/注册表如果卡住，也不影响截图线程。
            if ("1".equals(System.getProperty("mcbridge.screenshot", ""))) {
                WorldShowcase.run(server);
            }

            try {
                java.util.List<String> dims = server.levelKeys().stream()
                        .map(k -> k.identifier().toString())
                        .sorted()
                        .collect(Collectors.toList());
                System.out.println("[hello] dimensions = " + dims);
                var biomeReg = server.registryAccess().lookupOrThrow(Registries.BIOME);
                long tfBiomes = biomeReg.keySet().stream()
                        .filter(k -> "twilightforest".equals(k.getNamespace()))
                        .count();
                System.out.println("[hello] twilightforest biomes = " + tfBiomes
                        + " / total " + biomeReg.size());
            } catch (Throwable t) {
                System.out.println("[hello] dimension probe failed: " + t);
            }

            try {
                int bad = 0;
                for (Block b : BuiltInRegistries.BLOCK) {
                    java.util.List<net.minecraft.world.level.block.state.BlockState> states;
                    try {
                        states = b.getStateDefinition().getPossibleStates();
                    } catch (Throwable t) {
                        System.out.println("[hello] block states unavailable: "
                                + BuiltInRegistries.BLOCK.getKey(b) + " -> " + t);
                        continue;
                    }
                    for (net.minecraft.world.level.block.state.BlockState st : states) {
                        try {
                            if (Block.getId(st) < 0) {
                                bad++;
                                if (bad <= 20) {
                                    System.out.println("[hello] unregistered block state: "
                                            + BuiltInRegistries.BLOCK.getKey(b) + " " + st);
                                }
                            }
                        } catch (Throwable t) {
                            bad++;
                            if (bad <= 20) {
                                System.out.println("[hello] block state id failed: "
                                        + BuiltInRegistries.BLOCK.getKey(b) + " -> " + t);
                            }
                        }
                    }
                }
                System.out.println("[hello] block state registry size = "
                        + Block.BLOCK_STATE_REGISTRY.size() + " / blocks "
                        + BuiltInRegistries.BLOCK.size() + " / bad=" + bad);
            } catch (Throwable t) {
                System.out.println("[hello] block state probe failed: " + t);
            }

            List<String> packs = server.getResourceManager().listPacks()
                    .map(PackResources::packId)
                    .collect(Collectors.toList());
            System.out.println("[hello] server packs = " + packs);
            System.out.println("[hello] server datapack mounted -> "
                    + packs.contains("mcbridge_mods_data"));

            // 掉落表不在 registryAccess 的合成根里（26.3 会报
            // Missing registry: minecraft:loot_table），它挂在
            // ReloadableServerRegistries$Holder#getLootTable 上。
            try {
                ResourceKey<LootTable> key = ResourceKey.create(Registries.LOOT_TABLE,
                        Identifier.parse("hello:blocks/init_block"));
                LootTable table = server.reloadableRegistries().getLootTable(key);
                System.out.println("[hello] server loot table hello:blocks/init_block -> "
                        + (table != null));
            } catch (Throwable t) {
                System.out.println("[hello] server loot table hello:blocks/init_block -> missing: " + t);
            }

            // 最硬的一条：真的走一遍 Block.getDrops —— 方块挖掉应该掉它自己。
            try {
                var level = server.overworld();
                var block = BuiltInRegistries.BLOCK.getValue(Identifier.parse("hello:init_block"));
                var drops = Block.getDrops(block.defaultBlockState(), level,
                        new net.minecraft.core.BlockPos(0, 64, 0), null);
                StringBuilder sb = new StringBuilder();
                for (ItemStack s : drops) {
                    sb.append(" [").append(s.getHoverName().getString())
                            .append(" x").append(s.getCount()).append("]");
                }
                System.out.println("[hello] block drops -> " + drops.size() + sb);
            } catch (Throwable t) {
                System.out.println("[hello] block drops -> failed: " + t);
            }

            int n = 0;            for (Item item : BuiltInRegistries.ITEM) {
                Identifier id = BuiltInRegistries.ITEM.getKey(item);
                if (id == null || "minecraft".equals(id.getNamespace())) {
                    continue;
                }
                ItemStack stack = new ItemStack(item);
                System.out.println("[hello] stack " + id + " -> name '"
                        + stack.getHoverName().getString() + "'");
                n++;
            }
            System.out.println("[hello] stacks built after world load = " + n);

            // 组件绑完之后，标签页内容才生成得出来。标题界面那次必然是 NPE。
            if (BootstrapMixin.tabRef != null) {
                BootstrapMixin.tabRef.buildContents(new CreativeModeTab.ItemDisplayParameters(
                        server.overworld().enabledFeatures(), true, server.registryAccess()));
                System.out.println("[hello] tab contents after world = "
                        + BootstrapMixin.tabRef.getDisplayItems().size() + " stack(s)");
                for (ItemStack s : BootstrapMixin.tabRef.getDisplayItems()) {
                    System.out.println("[hello] tab has -> " + s.getHoverName().getString()
                            + " x" + s.getCount());
                }
            }
        } catch (Throwable t) {
            System.out.println("[hello] server probe failed: " + t);
            t.printStackTrace();
        }
    }
}
