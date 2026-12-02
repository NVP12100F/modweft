package example.mixin;

import example.HelloMod;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * 挂在注册表 bootstrap 上的 mixin。
 *
 * 注册窗口被夹在"注册表建好"和"冻结"之间，但这两件事不是一次做完的。
 * BuiltInRegistries.bootStrap() 的骨架是：
 *
 *   createContents()   → 把每个注册表的内容灌进去（原版 tab 也在这一步）
 *   freeze()           → 逐个 freeze
 *   validate(REGISTRY) → 检查各注册表内部一致性
 *
 * 所以窗口有两个层次：
 *   · 物品：createContents() 之前就行，Bootstrap.bootStrap() 的偏移 72 那一跳
 *     进来时 REGISTRY 已经非空（否则它自己会抛 Unable to load registries）。
 *   · 创造模式标签页：必须等原版 tab 都注册完。否则列位查重拿到的是空表，
 *     挑一个 BOTTOM:0 撞上 "Tools & Utilities"，validate() 直接抛
 *     Duplicate position。
 *     也就是要挂在 createContents() 的尾巴上 —— 那时 tab 齐了、还没 freeze。
 */
public final class BootstrapMixin {

    private BootstrapMixin() {}

    /** 给进世界之后的探针用：那时候组件绑了，标签页内容才生成得出来。 */
    public static CreativeModeTab tabRef;

    public static void beforeBootstrap() {
        System.out.println("[hello] bootStrap() entered");
    }

    public static void beforeRegistryBootstrap() {
        System.out.println("[hello] BuiltInRegistries.bootStrap() entering, registering...");
        try {
            Identifier id = Identifier.parse("hello:test_item");
            ResourceKey<Item> key = ResourceKey.create(Registries.ITEM, id);
            Item.Properties props = new Item.Properties().setId(key);
            Item item = new Item(props);
            Registry.register(BuiltInRegistries.ITEM, key, item);
            System.out.println("[hello] registered item -> " + item);
            System.out.println("[hello] containsKey? "
                    + BuiltInRegistries.ITEM.containsKey(id));
            System.out.println("[hello] getValue -> "
                    + BuiltInRegistries.ITEM.getValue(id));
        } catch (Throwable t) {
            System.out.println("[hello] register failed: " + t);
            t.printStackTrace();
        }

        // 方块是两件东西：BLOCK 注册表里的方块，和 ITEM 注册表里代表它的物品。
        // 少注册后者，方块能放但没有物品形态，创造模式里也拿不到。
        //
        // 注意：这里**不注册**方块。原因见 afterRegistryContents() 的注释 ——
        // 方块的状态 id 是 Blocks.<clinit> 分配的，早于它注册就拿不到 id。
    }

    /**
     * createContents() 刚跑完：原版 tab 全部就位，注册表还没 freeze。
     * CreativeModeTab$Output 在 InnerClasses 属性里是 protected，
     * 外部模组写不了 lambda，所以 generator 只能用反射代理造。
     */
    public static void afterRegistryContents() {
        System.out.println("[hello] createContents done, registry still writable");

        // 方块为什么在这里注册，而不是 bootStrap() 的 HEAD：
        //
        // 26.3 的方块状态 id 不是在 Block 构造时分配的。Blocks 类的静态初始化块里
        // 有一段循环，遍历所有原版方块、对每个 BlockState 调 BLOCK_STATE_REGISTRY.add()
        // 再调 state.initCache()。Blocks.<clinit> 要等到 createContents() 里第一次
        // 引用 Blocks.AIR 才触发；在那之前造出来的方块没有 id —— Block.getId(state)
        // 返回 0，而 0 在客户端就是 air。
        //
        // 结果就是：服务端 setBlockAndUpdate 成功、回读也是 hello:init_block，
        // 但发出的方块更新包带的是 state id 0，客户端老老实实存成空气，画面里什么都没有。
        //
        // 所以方块必须等原版方块灌完之后再注册，然后自己补上这两步。
        try {
            // 强制触发 Blocks.<clinit>：它才是给方块状态分配 id 的那段循环。
            // 这个类初始化是幂等的，createContents() 里多半也已经触发过了。
            Class.forName("net.minecraft.world.level.block.Blocks", true,
                    BootstrapMixin.class.getClassLoader());
            Block air = BuiltInRegistries.BLOCK.getValue(Identifier.parse("minecraft:air"));
            System.out.println("[hello] air state id = " + Block.getId(air.defaultBlockState())
                    + " (必须是 0，否则 id 分配顺序已经乱了)");

            Identifier blockId = Identifier.parse("hello:init_block");
            if (BuiltInRegistries.BLOCK.containsKey(blockId)) {
                System.out.println("[hello] block already registered, skip");
            } else {
                ResourceKey<Block> blockKey = ResourceKey.create(Registries.BLOCK, blockId);
                Block block = new Block(net.minecraft.world.level.block.state.BlockBehaviour
                        .Properties.of().setId(blockKey));
                Registry.register(BuiltInRegistries.BLOCK, blockKey, block);

                int assigned = 0;
                for (net.minecraft.world.level.block.state.BlockState st
                        : block.getStateDefinition().getPossibleStates()) {
                    Block.BLOCK_STATE_REGISTRY.add(st);
                    st.initCache();
                    assigned++;
                }

                ResourceKey<Item> blockItemKey = ResourceKey.create(Registries.ITEM, blockId);
                Item blockItem = new BlockItem(block, new Item.Properties().setId(blockItemKey));
                Registry.register(BuiltInRegistries.ITEM, blockItemKey, blockItem);

                System.out.println("[hello] registered block -> " + blockId
                        + " BLOCK? " + BuiltInRegistries.BLOCK.containsKey(blockId)
                        + " ITEM? " + BuiltInRegistries.ITEM.containsKey(blockId)
                        + " states=" + assigned
                        + " id=" + Block.getId(block.defaultBlockState()));
            }
        } catch (Throwable t) {
            System.out.println("[hello] block register failed: " + t);
            t.printStackTrace();
        }

        try {
            Item item = HelloMod.initItem;
            if (item == null) {
                // 混加时 HelloMod 可能被 MixinAwareLoader 和系统类加载器各加载一份，
                // 静态把手看到的是 null，但注册表里的物品是同一个。按 id 兜底取。
                Identifier itemId = Identifier.parse("hello:init_item");
                if (BuiltInRegistries.ITEM.containsKey(itemId)) {
                    item = BuiltInRegistries.ITEM.getValue(itemId);
                } else {
                    // init_item 要等 registry window 的 mod 初始化才注册；
                    // createContents 阶段先用 beforeRegistryBootstrap 已注册的探针物品。
                    Identifier probeId = Identifier.parse("hello:test_item");
                    if (BuiltInRegistries.ITEM.containsKey(probeId)) {
                        item = BuiltInRegistries.ITEM.getValue(probeId);
                    }
                }
            }
            if (item == null) {
                System.out.println("[hello] no item, skip tab");
                return;
            }

            // 列位不能读现存 tab 来探测。
            // createContents() 用的是 LOADERS.forEach + WritableRegistry 的 pending 机制，
            // 返回时条目还处在 unbound 状态，碰一下 row()/column() 就是
            // "Trying to access unbound value 'minecraft:building_blocks'"。
            // 绑定要等 freeze() 才发生，而 freeze() 之后又不能注册了。
            //
            // 26.3 的两行标签页各有 7 个列位，全被原版占满（5 个内容页 + 2 个固定页：
            // 搜索/背包）。模组页只能落在第 8 个列位（column 7）。而原版 GUI 的标签贴图
            // 数组只有 7 项、extractTabButton 又用 Mth.clamp(column, 0, arraylength) 取下标，
            // 第 8 个列位会 ArrayIndexOutOfBounds —— 客户端一开创造物品栏就崩。
            // 所以加载器在打开界面之前把四张贴图数组各扩到 9 项（见 TabShowcase），
            // 让模组页真的能画出来，而不是靠改注册表位置骗过校验。
            int column = 7;
            System.out.println("[hello] picking BOTTOM:" + column + " (probe is impossible: tabs are unbound here)");

            Class<?> genItf = Class.forName(
                    "net.minecraft.world.item.CreativeModeTab$DisplayItemsGenerator");
            Class<?> outItf = Class.forName(
                    "net.minecraft.world.item.CreativeModeTab$Output");
            java.lang.reflect.Method outAccept = outItf.getMethod(
                    "accept", net.minecraft.world.level.ItemLike.class);

            // 这个标签页不再只放自己那一个物品。它把注册表里所有非 minecraft
            // 命名空间的物品都收进来 —— 这就是"加载器"该有的行为：哪个模组注册了什么，
            // 玩家就能在创造模式里看见什么，而不是靠加载器写死一张清单。
            java.util.List<String> collected = new java.util.ArrayList<>();
            Object generator = java.lang.reflect.Proxy.newProxyInstance(
                    BootstrapMixin.class.getClassLoader(),
                    new Class<?>[]{genItf},
                    (proxy, method, margs) -> {
                        if ("accept".equals(method.getName())
                                && margs != null && margs.length == 2) {
                            for (java.util.Map.Entry<ResourceKey<Item>, Item> e
                                    : BuiltInRegistries.ITEM.entrySet()) {
                                Identifier id = e.getKey().identifier();
                                if ("minecraft".equals(id.getNamespace())) {
                                    continue;
                                }
                                try {
                                    outAccept.invoke(margs[1], e.getValue());
                                    collected.add(id.toString());
                                } catch (Throwable fail) {
                                    Throwable cause = fail.getCause() == null ? fail : fail.getCause();
                                    System.out.println("[hello] tab accept failed for " + id
                                            + ": " + cause);
                                }
                            }
                            System.out.println("[hello] tab collected " + collected.size()
                                    + " mod item(s): " + collected);
                        }
                        return null;
                    });

            final Item tabItem = item;
            CreativeModeTab tab = CreativeModeTab.builder(CreativeModeTab.Row.BOTTOM, column)
                    .title(Component.literal("Bridge Mods"))
                    .icon(() -> new ItemStack(tabItem))
                    .displayItems((CreativeModeTab.DisplayItemsGenerator) generator)
                    .build();
            Identifier tabId = Identifier.parse("hello:tab");
            ResourceKey<CreativeModeTab> tabKey =
                    ResourceKey.create(Registries.CREATIVE_MODE_TAB, tabId);
            Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, tabKey, tab);
            tabRef = tab;
            System.out.println("[hello] creative tab registered -> " + tabId
                    + " containsKey? "
                    + BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(tabId));
            // 这里不能顺手把内容生成一遍：物品的 holder 要等 freeze() 才绑定，
            // 现在调 Output.accept 会在 ItemStack.<init> 里撞 "Components not bound yet"。
            // 内容那部分断言放到 ScreenMixin 里 —— 那时注册表早就冻完了。
        } catch (Throwable t) {
            System.out.println("[hello] tab register failed: " + t);
            t.printStackTrace();
        }
    }

    public static void afterBootstrap() {
        System.out.println("[hello] bootstrap finished");
    }
}
