package example.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * 进世界之后的视觉取证。
 *
 * 程序的断言只能证明"注册表里有这个方块"，证明不了"它看起来是个方块"。
 * 这里站到玩家视角：把玩家围进一间 5×5×4 的 hello:init_block 屋子，
 * 等客户端把区块和光照刷完，再调游戏自己的 Screenshot.grab 落一张 PNG。
 *
 * 时序坑：
 *   1. MinecraftServer#loadLevel 的尾部玩家还没进来（那时 getPlayers() 是空的），所以要等。
 *   2. 改世界只能在服务器线程（server.execute），截图只能在渲染线程（mc.execute）。
 *   3. 客户端可能还没收到我们改过的区块 —— 所以这里持续重放 10 秒，并做双向回读。
 */
public final class WorldShowcase {

    private WorldShowcase() {}

    private static boolean sodiumTest() {
        return "1".equals(System.getProperty("mcbridge.sodium.test", ""));
    }

    public static void run(MinecraftServer server) {
        Thread planner = new Thread(() -> {
            try {
                ServerPlayer sp = null;
                for (int i = 0; i < 960; i++) {
                    List<ServerPlayer> players = server.getPlayerList().getPlayers();
                    if (!players.isEmpty()) {
                        sp = players.get(0);
                        break;
                    }
                    Thread.sleep(250);
                }
                if (sp == null) {
                    System.out.println("[hello] showcase skipped: player never joined");
                    return;
                }
                final ServerPlayer player = sp;
                Minecraft.getInstance().execute(() -> {
                    System.out.println("[client] registry before teleport: blocks="
                            + net.minecraft.core.registries.BuiltInRegistries.BLOCK.size()
                            + " blockStates=" + net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.size()
                            + " dimension=" + (Minecraft.getInstance().level == null ? "null"
                            : Minecraft.getInstance().level.dimension().identifier()));
                });
                server.execute(() -> buildWall(server, player));
            } catch (Throwable t) {
                System.out.println("[hello] showcase planner failed: " + t);
                t.printStackTrace();
            }
        }, "mcbridge-showcase-plan");
        planner.setDaemon(true);
        planner.start();
    }

    private static int placeShell(ServerLevel level, ServerPlayer sp, BlockState state) {
        int placed = 0;
        for (int ox = -6; ox <= 6; ox++) {
            for (int oz = -6; oz <= 6; oz++) {
                level.setBlockAndUpdate(BlockPos.containing(sp.getX() + ox, sp.getY() - 1, sp.getZ() + oz), state);
                placed++;
            }
        }
        // 只铺地板，不再围一圈实心方块：实心外壳会参与 Sodium 的遮挡剔除，
        // 把玩家包在盒子里时外面地形会被整片剔除，看起来像没渲染。
        // 非 Sodium 基线仍放一条 3 格高的矮条，给回读/计数检查一个可见目标。
        if (!sodiumTest()) {
            for (int ox = 2; ox <= 4; ox++) {
                level.setBlockAndUpdate(BlockPos.containing(sp.getX() + ox, sp.getY() + 1, sp.getZ()), state);
                placed++;
            }
        }
        return placed;
    }

    /** 把 TFBlocks 里所有方块的状态补进 BLOCK_STATE_REGISTRY，修掉重复实例的 -1 id。 */
    private static void ensureTFBlockStates() {
        int added = 0;
        try {
            Class<?> c = Class.forName("twilightforest.init.TFBlocks");
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        || !net.minecraft.world.level.block.Block.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                f.setAccessible(true);
                Object v = f.get(null);
                if (!(v instanceof net.minecraft.world.level.block.Block b)) {
                    continue;
                }
                for (net.minecraft.world.level.block.state.BlockState st
                        : b.getStateDefinition().getPossibleStates()) {
                    if (net.minecraft.world.level.block.Block.getId(st) < 0) {
                        net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.add(st);
                        added++;
                    }
                }
            }
            System.out.println("[tf] block states registered += " + added
                    + " / registry " + net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.size());
        } catch (Throwable t) {
            System.out.println("[tf] register block states failed: " + t);
        }
    }

    /** 在树篱迷宫上方搭一个暮色方块平台：既不遮住自然地形，也能近距离看清贴图。 */
    private static BlockPos buildTfPlatform(ServerLevel level, BlockPos ground) {
        int y = ground.getY() + 8;
        String[] ids = {
                "twilightforest:twilight_oak_log",
                "twilightforest:mazestone",
                "twilightforest:aurora_block",
                "twilightforest:canopy_planks"
        };
        Block[] blocks = new Block[ids.length];
        for (int i = 0; i < ids.length; i++) {
            Block b = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse(ids[i]));
            blocks[i] = b == null ? net.minecraft.world.level.block.Blocks.STONE : b;
        }
        int placed = 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                int idx = Math.floorMod(dx + dz, blocks.length);
                level.setBlockAndUpdate(new BlockPos(ground.getX() + dx, y - 1, ground.getZ() + dz),
                        blocks[idx].defaultBlockState());
                placed++;
            }
        }
        System.out.println("[tf] platform blocks placed=" + placed + " at y=" + (y - 1));
        int cleared = 0;
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int dy = 0; dy <= 4; dy++) {
                    BlockPos air = new BlockPos(ground.getX() + dx, y + dy, ground.getZ() + dz);
                    if (!level.getBlockState(air).isAir()) {
                        level.setBlockAndUpdate(air, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                        cleared++;
                    }
                }
            }
        }
        System.out.println("[tf] platform cleared blocks=" + cleared);
        return new BlockPos(ground.getX(), y, ground.getZ());
    }

    /** 0,0 常常落在树篱迷宫，找一块开阔的暮色森林做截图场景。 */
    private static BlockPos findScenicSpot(ServerLevel level) {
        String[] preferred = {"clearing", "forest", "dark_forest", "enchanted_forest", "firefly_forest"};
        for (String want : preferred) {
            for (int radius = 128; radius <= 1024; radius += 64) {
                for (int dx = -radius; dx <= radius; dx += 64) {
                    for (int dz = -radius; dz <= radius; dz += 64) {
                        if (radius > 0 && Math.abs(dx) != radius && Math.abs(dz) != radius) {
                            continue;
                        }
                        BlockPos pos = new BlockPos(dx, 64, dz);
                        String name = level.getBiome(pos).unwrapKey()
                                .map(k -> k.identifier().toString()).orElse("");
                        if (name.startsWith("twilightforest:")
                                && name.contains(want)
                                && level.getHeightmapPos(
                                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                                        pos).getY() > 5) {
                            System.out.println("[tf] scenic biome " + name + " at " + pos);
                            return pos;
                        }
                    }
                }
            }
        }
        System.out.println("[tf] scenic spot fallback 0,0");
        return new BlockPos(0, 64, 0);
    }

    /** 把有代表性的暮色方块摆到玩家面前，验证方块模型/贴图而不是只看注册表。 */
    private static void placeTfShowBlocks(ServerLevel level, ServerPlayer sp) {
        BlockPos base = sp.blockPosition().offset(-8, 2, 8);
        String[] ids = {
                "twilightforest:twilight_oak_log",
                "twilightforest:canopy_leaves",
                "twilightforest:mazestone",
                "twilightforest:aurora_block",
                "twilightforest:firefly_jar",
                "twilightforest:torchberry_plant",
                "twilightforest:moss_patch",
                "twilightforest:mushgloom",
                "twilightforest:hedge"
        };
        int placed = 0;
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            Block b = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse(ids[i]));
            if (b == null) {
                missing.add(ids[i]);
                continue;
            }
            BlockPos p = base.offset(i % 3, 0, i / 3);
            level.setBlockAndUpdate(p, b.defaultBlockState());
            placed++;
        }
        System.out.println("[tf] showcase blocks placed=" + placed + " missing=" + missing);
    }

    /** 用真实的 RecipeManager 跑一次暮色木板配方，验证 Ingredient/Codec/输出都能工作。 */
    private static void testTfRecipe(ServerLevel level) {
        try {
            net.minecraft.world.item.Item logItem =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getValue(net.minecraft.resources.Identifier.parse(
                                    "twilightforest:twilight_oak_log"));
            if (logItem == null) {
                System.out.println("[tf] recipe test: twilight_oak_log item missing");
                return;
            }
            net.minecraft.world.item.crafting.CraftingInput input =
                    net.minecraft.world.item.crafting.CraftingInput.of(1, 1,
                            java.util.List.of(new net.minecraft.world.item.ItemStack(logItem)));
            java.util.Optional<? extends net.minecraft.world.item.crafting.RecipeHolder<?>> found =
                    level.getServer().getRecipeManager().getRecipeFor(
                            net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, level);
            if (found.isEmpty()) {
                System.out.println("[tf] recipe test: no match for twilight_oak_log");
                return;
            }
            Object value = found.get().value();
            net.minecraft.world.item.ItemStack out =
                    (net.minecraft.world.item.ItemStack)
                            ((net.minecraft.world.item.crafting.Recipe) value).assemble(input);
            System.out.println("[tf] recipe test -> " + out.getCount() + "x "
                    + out.getHoverName().getString()
                    + " id=" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(out.getItem())
                    + " recipe=" + found.get().id().identifier());
        } catch (Throwable t) {
            System.out.println("[tf] recipe test failed: " + t);
            t.printStackTrace(System.out);
        }
    }

    /** 按 TF 的 2x2 水+草边+植物规则建一个真传送门，再调它自己的点火入口。 */
    private static Object setupTfPortal(ServerLevel level, ServerPlayer sp) {
        Object transitionResult = null;
        try {
            BlockPos base = sp.blockPosition().offset(-5, 2, 4);
            BlockState water = net.minecraft.world.level.block.Blocks.WATER.defaultBlockState();
            BlockState grass = net.minecraft.world.level.block.Blocks.GRASS_BLOCK.defaultBlockState();
            BlockState stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
            Block flowerBlock = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse("minecraft:dandelion"));
            BlockState flower = flowerBlock == null
                    ? net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState()
                    : flowerBlock.defaultBlockState();
            for (int dx = -1; dx <= 2; dx++) {
                for (int dz = -1; dz <= 2; dz++) {
                    BlockPos p = base.offset(dx, 0, dz);
                    level.setBlockAndUpdate(p.below(), stone);
                    boolean pool = dx >= 0 && dx <= 1 && dz >= 0 && dz <= 1;
                    if (pool) {
                        level.setBlockAndUpdate(p, water);
                        level.setBlockAndUpdate(p.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                    } else {
                        level.setBlockAndUpdate(p, grass);
                        level.setBlockAndUpdate(p.above(), flower);
                    }
                }
            }
            net.minecraft.world.entity.item.ItemEntity diamond =
                    new net.minecraft.world.entity.item.ItemEntity(level,
                            base.getX() + 0.5, base.getY() + 1.0, base.getZ() + 0.5,
                            new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
            Class<?> portalClass = Class.forName("twilightforest.block.TFPortalBlock");
            Object portalBlock = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse("twilightforest:twilight_portal"));
            java.lang.reflect.Method create = portalClass.getMethod("tryToCreatePortal",
                    ServerLevel.class, BlockPos.class,
                    net.minecraft.world.entity.item.ItemEntity.class,
                    net.minecraft.world.entity.player.Player.class);
            Object result = create.invoke(portalBlock, level, base, diamond, sp);
            int portals = 0;
            for (int dx = -2; dx <= 3; dx++) {
                for (int dz = -2; dz <= 3; dz++) {
                    for (int dy = -1; dy <= 2; dy++) {
                        BlockState s = level.getBlockState(base.offset(dx, dy, dz));
                        if (s.getBlock() == net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                .getValue(net.minecraft.resources.Identifier.parse(
                                        "twilightforest:twilight_portal"))) {
                            portals++;
                        }
                    }
                }
            }
            System.out.println("[tf] portal create=" + result + " blocks=" + portals
                    + " base=" + base + " sample=" + level.getBlockState(base));
            try {
                java.lang.reflect.Method dest = portalClass.getMethod("getPortalDestination",
                        ServerLevel.class, net.minecraft.world.entity.Entity.class, BlockPos.class);
                Object transition = dest.invoke(portalBlock, level, sp, base);
                transitionResult = transition;
                String target = "null";
                if (transition != null) {
                    Object newLevel = transition.getClass().getMethod("newLevel").invoke(transition);
                    Object position = transition.getClass().getMethod("position").invoke(transition);
                    String dim = ((ServerLevel) newLevel).dimension().identifier().toString();
                    target = dim + " @ " + position;
                }
                System.out.println("[tf] portal destination -> " + target);
            } catch (Throwable t) {
                Throwable cause = t;
                while (cause instanceof java.lang.reflect.InvocationTargetException
                        && cause.getCause() != null) {
                    cause = cause.getCause();
                }
                System.out.println("[tf] portal destination failed: " + t
                        + " | cause=" + cause);
                cause.printStackTrace(System.out);
            }
        } catch (Throwable t) {
            System.out.println("[tf] portal setup failed: " + t);
            t.printStackTrace(System.out);
        }
        return transitionResult;
    }

    private static void buildWall(MinecraftServer server, ServerPlayer sp) {
        try {
            boolean tfWorld = "1".equals(System.getProperty("mcbridge.tfworld", ""));
            ServerLevel level = server.overworld();
            if (tfWorld) {
                ensureTFBlockStates();
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> key =
                        net.minecraft.resources.ResourceKey.create(
                                net.minecraft.core.registries.Registries.DIMENSION,
                                net.minecraft.resources.Identifier.parse(
                                        "twilightforest:twilight_forest"));
                level = server.getLevel(key);
                if (level == null) {
                    System.out.println("[tf] twilight_forest level missing");
                    return;
                }
                net.minecraft.core.BlockPos scenic = findScenicSpot(level);
                net.minecraft.core.BlockPos spawn = level.getHeightmapPos(
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                        scenic).above();
                spawn = buildTfPlatform(level, spawn);
                net.minecraft.core.BlockPos originalPos = sp.blockPosition();
                try {
                    Object owTransition = setupTfPortal(server.overworld(), sp);
                    if (owTransition instanceof net.minecraft.world.level.portal.TeleportTransition tt) {
                        sp.teleport(tt);
                        System.out.println("[tf] portal travel -> player dim "
                                + sp.level().dimension().identifier()
                                + " pos " + sp.blockPosition());
                    }
                } catch (Throwable t) {
                    System.out.println("[tf] portal travel failed: " + t);
                }
                sp.teleportTo(level, spawn.getX() + 0.5, spawn.getY() + 4.0,
                        spawn.getZ() + 0.5, java.util.Set.of(), 45.0f, 30.0f, true);
                sp.setNoGravity(true);
                System.out.println("[tf] teleported player to " + spawn
                        + " | player dim " + sp.level().dimension().identifier()
                        + " | level dim " + level.dimension().identifier());
                try {
                    net.minecraft.world.entity.EntityType<?> boar =
                            net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                                    .getValue(net.minecraft.resources.Identifier.parse(
                                            "twilightforest:boar"));
                    Object spawned = boar.spawn(level, spawn.offset(2, 0, 3),
                            net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                    if (spawned instanceof net.minecraft.world.entity.Mob mob) {
                        mob.setNoAi(true);
                        mob.setPos(spawn.getX() + 2.5, spawn.getY(), spawn.getZ() + 3.5);
                    }
                    System.out.println("[tf] spawned boar -> " + spawned);
                } catch (Throwable t) {
                    System.out.println("[tf] boar spawn failed: " + t);
                }
                try {
                    setupTfPortal(level, sp);
                    testTfRecipe(level);
                } catch (Throwable t) {
                    System.out.println("[tf] showcase blocks/portal failed: " + t);
                }
                if ("1".equals(System.getProperty("mcbridge.tfwalk", ""))) {
                    final ServerLevel walkLevel = level;
                    final ServerPlayer walkPlayer = sp;
                    final BlockPos walkSpawn = spawn;
                    Thread walker = new Thread(() -> {
                        try {
                            Thread.sleep(3000);
                            for (int step = 1; step <= 8; step++) {
                                final int dx = step * 4;
                                final int stepNo = step;
                                server.execute(() -> {
                                    try {
                                        BlockPos p = walkLevel.getHeightmapPos(
                                                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                                                new BlockPos(walkSpawn.getX() + dx, 0, walkSpawn.getZ())).above();
                                        walkPlayer.teleportTo(walkLevel, p.getX() + 0.5, p.getY() + 1.0,
                                                p.getZ() + 0.5, java.util.Set.of(),
                                                walkPlayer.getYRot(), walkPlayer.getXRot(), true);
                                        System.out.println("[tf] walk step " + stepNo + " -> " + p
                                                + " | chunk " + (p.getX() >> 4) + "," + (p.getZ() >> 4)
                                                + " loaded=" + walkLevel.hasChunkAt(p));
                                    } catch (Throwable t) {
                                        System.out.println("[tf] walk step " + stepNo + " failed: " + t);
                                    }
                                });
                                Thread.sleep(5000);
                            }
                            System.out.println("[tf] walk finished");
                        } catch (Throwable t) {
                            System.out.println("[tf] walker failed: " + t);
                        }
                    }, "mcbridge-tf-walk");
                    walker.setDaemon(true);
                    walker.start();
                }
                try {
                    java.lang.reflect.Field rf = net.minecraft.world.item.crafting.RecipeManager.class
                            .getDeclaredField("recipes");
                    rf.setAccessible(true);
                    Object map = rf.get(server.getRecipeManager());
                    java.lang.reflect.Method values = map.getClass().getMethod("values");
                    java.util.Collection<?> all = (java.util.Collection<?>) values.invoke(map);
                    int tf = 0;
                    for (Object holder : all) {
                        String s = String.valueOf(holder);
                        if (s.contains("twilightforest:")) {
                            tf++;
                        }
                    }
                    System.out.println("[tf] recipes total=" + all.size() + " twilight=" + tf);
                } catch (Throwable t) {
                    System.out.println("[tf] recipe count failed: " + t);
                }
                try {
                    var lookup = server.registryAccess()
                            .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
                    long biomes = lookup.listElements()
                            .filter(h -> h.key().identifier().getNamespace().equals("twilightforest"))
                            .count();
                    var structures = server.registryAccess()
                            .lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
                    long structs = structures.listElements()
                            .filter(h -> h.key().identifier().getNamespace().equals("twilightforest"))
                            .count();
                    System.out.println("[tf] dynamic registry: biomes=" + biomes
                            + " structures=" + structs);
                } catch (Throwable t) {
                    System.out.println("[tf] registry count failed: " + t);
                }
                try {
                    int badStates = 0;
                    int tfBlocks = 0;
                    StringBuilder bad = new StringBuilder();
                    for (net.minecraft.world.level.block.Block b
                            : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
                        net.minecraft.resources.Identifier id =
                                net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b);
                        if (id == null || !"twilightforest".equals(id.getNamespace())) {
                            continue;
                        }
                        tfBlocks++;
                        for (BlockState st : b.getStateDefinition().getPossibleStates()) {
                            int stateId = net.minecraft.world.level.block.Block.getId(st);
                            if (stateId < 0) {
                                badStates++;
                                if (bad.length() < 300) {
                                    bad.append(' ').append(id).append('[').append(st).append(']');
                                }
                            }
                        }
                    }
                    System.out.println("[tf] blocks=" + tfBlocks + " badStateIds=" + badStates
                            + " blockStateRegistry=" + net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.size()
                            + " bad:" + bad);
                } catch (Throwable t) {
                    System.out.println("[tf] block state scan failed: " + t);
                }
                try {
                    int bad = 0;
                    StringBuilder detail = new StringBuilder();
                    int cx = originalPos.getX() >> 4;
                    int cz = originalPos.getZ() >> 4;
                    for (int x = cx << 4; x < (cx << 4) + 16; x++) {
                        for (int z = cz << 4; z < (cz << 4) + 16; z++) {
                            for (int y = -64; y <= 320; y++) {
                                BlockPos p = new BlockPos(x, y, z);
                                BlockState st = level.getBlockState(p);
                                if (Block.getId(st) < 0) {
                                    bad++;
                                    if (detail.length() < 400) {
                                        detail.append(' ').append(p).append('=')
                                                .append(st).append('/')
                                                .append(st.getBlock().getClass().getName());
                                    }
                                }
                            }
                        }
                    }
                    System.out.println("[tf] player chunk(" + cx + "," + cz + ") scan badStates=" + bad + detail);
                } catch (Throwable t) {
                    System.out.println("[tf] chunk state scan failed: " + t);
                }
                try {
                    var biomeReg = server.registryAccess()
                            .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
                    int badBiomes = 0;
                    StringBuilder detail = new StringBuilder();
                    for (int x = -32; x <= -17; x += 4) {
                        for (int z = 0; z <= 15; z += 4) {
                            for (int y = -64; y <= 320; y += 16) {
                                net.minecraft.core.BlockPos p = new net.minecraft.core.BlockPos(x, y, z);
                                net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> h =
                                        level.getBiome(p);
                                int id = biomeReg.getId(h.value());
                                if (id < 0) {
                                    badBiomes++;
                                    if (detail.length() < 400) {
                                        detail.append(' ').append(p).append('=')
                                                .append(h.unwrapKey().map(k -> k.identifier().toString()).orElse("?"))
                                                .append('/').append(h.value());
                                    }
                                }
                            }
                        }
                    }
                    System.out.println("[tf] chunk(-2,0) scan badBiomes=" + badBiomes + detail);
                } catch (Throwable t) {
                    System.out.println("[tf] biome scan failed: " + t);
                }
                try {
                    net.minecraft.world.level.chunk.LevelChunk c =
                            (net.minecraft.world.level.chunk.LevelChunk) level.getChunk(-2, 0);
                    int badPaletteIds = 0;
                    StringBuilder detail = new StringBuilder();
                    for (net.minecraft.world.level.chunk.LevelChunkSection sec : c.getSections()) {
                        Object[] pcs = new Object[]{sec.getStates(), sec.getBiomes()};
                        for (Object pc : pcs) {
                            if (pc == null) continue;
                            java.lang.reflect.Field dataF = pc.getClass().getDeclaredField("data");
                            dataF.setAccessible(true);
                            Object data = dataF.get(pc);
                            Object palette = data.getClass().getMethod("palette").invoke(data);
                            java.lang.reflect.Field strategyF = pc.getClass().getDeclaredField("strategy");
                            strategyF.setAccessible(true);
                            Object strategy = strategyF.get(pc);
                            Object globalMap = strategy.getClass().getMethod("globalMap").invoke(strategy);
                            java.lang.reflect.Method getId = net.minecraft.core.IdMap.class
                                    .getMethod("getId", Object.class);
                            int size = (int) palette.getClass().getMethod("getSize").invoke(palette);
                            java.lang.reflect.Method valueFor = palette.getClass().getMethod("valueFor", int.class);
                            for (int i = 0; i < size; i++) {
                                Object v = valueFor.invoke(palette, i);
                                int gid = (int) getId.invoke(globalMap, v);
                                if (v == null || gid < 0) {
                                    badPaletteIds++;
                                    if (detail.length() < 900) {
                                        String extra = "";
                                        if (pc == sec.getStates() && v instanceof net.minecraft.world.level.block.state.BlockState bs) {
                                            Block blk = bs.getBlock();
                                            var regKey = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(blk);
                                            Block reg = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(regKey);
                                            extra = " key=" + regKey
                                                    + " blkLoader=" + blk.getClass().getClassLoader()
                                                    + " regBlkLoader=" + (reg == null ? "null" : reg.getClass().getClassLoader())
                                                    + " sameBlk=" + (blk == reg)
                                                    + " defaultSame=" + (reg != null && bs == reg.defaultBlockState());
                                        }
                                        detail.append(" ").append(pc == sec.getStates() ? "blocks" : "biomes")
                                                .append(" palette=").append(palette.getClass().getSimpleName())
                                                .append(" i=").append(i).append(" v=").append(v)
                                                .append(" gid=").append(gid).append(extra);
                                    }
                                }
                            }
                        }
                    }
                    System.out.println("[tf] chunk(-2,0) palette badIds=" + badPaletteIds + detail);
                } catch (Throwable t) {
                    System.out.println("[tf] palette scan failed: " + t);
                }
            }
            final ServerLevel world = level;
            Block block = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse("hello:init_block"));
            BlockState state = block.defaultBlockState();

            // 站到树冠/地形之上，避免镜头被出生点的树叶挡住。只用于 Sodium 渲染测试。
            if (sodiumTest()) {
                sp.teleportTo(sp.getX(), 150.0, sp.getZ());
                // 空中没有方块，服务端 tick 会把玩家慢慢拉回地面；测试期间锁住重力。
                sp.setNoGravity(true);
                System.out.println("[hello] teleported showcase player to y=150");
            }

            // Sodium 测试要看的是真实地形，不是脚下这块 13x13 测试地板：
            // 相机俯视时地板会占满整个画面，把地形全挡住。
            int placed = (sodiumTest() || tfWorld) ? 0 : placeShell(level, sp, state);
            System.out.println("[hello] showcase placed " + placed + " hello:init_block, player at "
                    + BlockPos.containing(sp.getX(), sp.getY(), sp.getZ()));

            BlockPos probe = BlockPos.containing(sp.getX() + 2, sp.getY() + 1, sp.getZ());
            System.out.println("[hello] showcase readback " + probe + " -> "
                    + level.getBlockState(probe) + " | player dim "
                    + sp.level().dimension().identifier() + " | server dim "
                    + level.dimension().identifier());
            int ours = 0;
            for (int ox = -3; ox <= 3; ox++) {
                for (int oz = -3; oz <= 3; oz++) {
                    for (int oy = 0; oy <= 2; oy++) {
                        if (level.getBlockState(BlockPos.containing(
                                sp.getX() + ox, sp.getY() + oy, sp.getZ() + oz)).is(block)) {
                            ours++;
                        }
                    }
                }
            }
            System.out.println("[hello] showcase our blocks around player = " + ours);

            // 对照实验：同一时刻、同一方法放下原版 stone。
            Block stone = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse("minecraft:stone"));
            BlockState stoneState = stone.defaultBlockState();
            if (!sodiumTest() && !tfWorld) {
                for (int dy = 0; dy <= 4; dy++) {
                    level.setBlockAndUpdate(BlockPos.containing(sp.getX() + 3, sp.getY() + dy, sp.getZ() - 3), stoneState);
                    level.setBlockAndUpdate(BlockPos.containing(sp.getX() + 3, sp.getY() + dy, sp.getZ() + 3), stoneState);
                }
            }
            System.out.println("[hello] showcase stone control at " + BlockPos.containing(sp.getX() + 3, sp.getY(), sp.getZ() - 3)
                    + " -> " + level.getBlockState(BlockPos.containing(sp.getX() + 3, sp.getY(), sp.getZ() - 3)));

            // 注册表对账：服务端说这个方块的状态 id 是 N，客户端能不能用 N 反查回同一个方块。
            // 如果客户端反查出来是 air，说明两边的 BlockState 调色板不一致 —— 那画面里
            // 永远看不到它，因为客户端会把 N 当成空气存进区块。
            int stateId = Block.getId(state);
            System.out.println("[server] state id = " + stateId
                    + " | BLOCK size = " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.size()
                    + " | BLOCK_STATE_REGISTRY size = " + Block.BLOCK_STATE_REGISTRY.size());

            // GUI 取证准备：九件有代表性的暮色物品放在快捷栏，方块放主手。
            // 一张世界截图同时证明：图标能渲染、物品真的在玩家身上、名字是中文的。
            String[] hotbarIds = {
                    "twilightforest:ironwood_sword",
                    "twilightforest:steeleaf_pickaxe",
                    "twilightforest:aurora_block",
                    "twilightforest:knightmetal_ingot",
                    "twilightforest:torchberries",
                    "twilightforest:maze_wafer",
                    "twilightforest:twilight_oak_log",
                    "twilightforest:magic_map",
                    "twilightforest:moonworm"
            };
            java.util.List<String> names = new java.util.ArrayList<>();
            for (int i = 0; i < hotbarIds.length; i++) {
                net.minecraft.world.item.Item item =
                        net.minecraft.core.registries.BuiltInRegistries.ITEM
                                .getValue(net.minecraft.resources.Identifier.parse(hotbarIds[i]));
                if (item == null) {
                    names.add(hotbarIds[i] + "(missing)");
                    continue;
                }
                net.minecraft.world.item.ItemStack stack =
                        new net.minecraft.world.item.ItemStack(item);
                sp.getInventory().setItem(i, stack);
                names.add(stack.getHoverName().getString());
            }
            net.minecraft.world.item.Item blockItem =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getValue(net.minecraft.resources.Identifier.parse(
                                    tfWorld ? "twilightforest:aurora_block" : "hello:init_block"));
            sp.getInventory().setItem(0, new net.minecraft.world.item.ItemStack(blockItem));
            sp.getInventory().setSelectedSlot(0);
            System.out.println("[hello] inventory filled -> " + names);
            try {
                server.getPlayerList().broadcastSystemMessage(
                        net.minecraft.network.chat.Component.literal(
                                "[Bridge] 已加载 " + names.size() + " 件模组物品: "
                                        + String.join(" / ", names)), false);
            } catch (Throwable t) {
                System.out.println("[hello] broadcast failed: " + t);
            }

            // 社区模组行为验收：只有在 -Dmcbridge.excavator=1/true 时才跑，
            // 不污染原有 87 项世界档的基线。
            String excavatorFlag = System.getProperty("mcbridge.excavator");
            if ("1".equals(excavatorFlag) || Boolean.parseBoolean(excavatorFlag)) {
                runExcavatorTest(level, sp);
            }

            // 持续重放 10 秒：如果只是"客户端区块还没到"，重放会把更新补上。
            Thread keeper = new Thread(() -> {                try {
                    for (int i = 0; i < 10; i++) {
                        Thread.sleep(1000);
                        server.execute(() -> {
                            if (sodiumTest() || tfWorld) {
                                return;
                            }
                            placeShell(world, sp, state);
                            for (int dy = 0; dy <= 4; dy++) {
                                world.setBlockAndUpdate(BlockPos.containing(sp.getX() + 3, sp.getY() + dy, sp.getZ() - 3), stoneState);
                                world.setBlockAndUpdate(BlockPos.containing(sp.getX() + 3, sp.getY() + dy, sp.getZ() + 3), stoneState);
                            }
                        });
                    }
                } catch (Throwable t) {
                    System.out.println("[hello] showcase keeper failed: " + t);
                }
            }, "mcbridge-showcase-keep");
            keeper.setDaemon(true);
            keeper.start();

            Minecraft mc = Minecraft.getInstance();
            final int expectId = stateId;
            Thread shooter = new Thread(() -> {
                try {
                    for (int i = 0; i < 240; i++) {
                        Thread.sleep(250);
                        if (mc.level != null && mc.player != null) {
                            break;
                        }
                    }
                    if (sodiumTest()) {
                        // 先俯视，再等完整帧：Sodium 下每帧可能很慢，若在截图前 0.5 秒才转视角，
                        // Screenshot.grab 抓到的还是上一帧的水平视角。
                        mc.execute(() -> {
                            if (mc.player != null) {
                                mc.player.setXRot(90.0f);
                                mc.player.xRotO = 90.0f;
                                try {
                                    Object camera = mc.gameRenderer.mainCamera();
                                    java.lang.reflect.Method setRotation = camera.getClass()
                                            .getDeclaredMethod("setRotation", float.class, float.class);
                                    setRotation.setAccessible(true);
                                    setRotation.invoke(camera, mc.player.getYRot(), 90.0f);
                                    System.out.println("[hello] forced camera pitch -> "
                                            + camera.getClass().getMethod("xRot").invoke(camera));
                                } catch (Throwable t) {
                                    System.out.println("[hello] force camera pitch failed: " + t);
                                }
                            }
                        });
                        Thread.sleep(90000);
                    } else {
                        Thread.sleep(tfWorld ? 60000 : 35000);
                    }
                    mc.execute(() -> {
                        if (mc.player == null || mc.level == null) {
                            System.out.println("[hello] screenshot skipped: player/level null");
                            return;
                        }
                        BlockPos cp = BlockPos.containing(mc.player.getX() + 2, mc.player.getY() + 1, mc.player.getZ());
                        System.out.println("[hello] client readback " + cp + " -> " + mc.level.getBlockState(cp)
                                + " | chunk loaded " + mc.level.hasChunkAt(cp)
                                + " | client player " + mc.player.blockPosition()
                                + " | xrot " + mc.player.getXRot()
                                + " viewXRot " + mc.player.getViewXRot(1.0f)
                                + " | client dim " + mc.level.dimension().identifier());
                        System.out.println("[client] stateById(" + expectId + ") -> " + Block.stateById(expectId)
                                + " | BLOCK size = " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.size()
                                + " | BLOCK_STATE_REGISTRY size = " + Block.BLOCK_STATE_REGISTRY.size());
                        System.out.println("[hello] showcase taking screenshot");
                        Screenshot.grab(mc, false);
                        // 世界截图之后再去开创造物品栏：同一帧里换界面会把世界那张也搞乱。
                        // Sodium 下每帧可能几十秒，两张截图会撞在同一秒的文件名上；
                        // 只有显式要求时才排第二张。
                        if (!sodiumTest() || "1".equals(System.getProperty("mcbridge.screenshot.tab", ""))) {
                        Thread tabShot = new Thread(() -> {
                            try {
                                Thread.sleep(1500);
                                TabShowcase.run(mc, BootstrapMixin.tabRef);
                            } catch (Throwable t) {
                                System.out.println("[hello] tab showcase schedule failed: " + t);
                            }
                        }, "mcbridge-tab-plan");
                        tabShot.setDaemon(true);
                        tabShot.start();
                        }
                    });
                } catch (Throwable t) {
                    System.out.println("[hello] showcase screenshot failed: " + t);
                }
            }, "mcbridge-showcase-shot");
            shooter.setDaemon(true);
            shooter.start();
        } catch (Throwable t) {
            System.out.println("[hello] showcase failed: " + t);
            t.printStackTrace();
        }
    }

    /**
     * 真行为验收：给玩家一把 Simple Excavators 的木铲，在墙上铺一个 3x3 石面，
     * 让服务端走一次 destroyBlock。判据是 3x3 里有几格变成空气。
     *
     * 只由 -Dmcbridge.excavator=1 触发；没有这个模组时只打一行 skip。
     */
    private static void runExcavatorTest(ServerLevel level, ServerPlayer sp) {
        try {
            net.minecraft.world.item.Item excavator =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM
                            .getValue(net.minecraft.resources.Identifier.parse(
                                    "simpleexcavators:wooden_excavator"));
            if (excavator == null) {
                System.out.println("[community] excavator test skipped: item missing");
                return;
            }

            // 玩家默认面朝 +Z；这里转成面朝 +X，正对 x+2 的墙。
            // 事件监听器会用 player.pick() 取命中面，所以朝向必须对。
            sp.setYRot(270.0f);
            sp.setYHeadRot(270.0f);
            sp.setXRot(0.0f);
            // 配置默认 sneakMines1x1=true；测试时确保玩家没有蹲着，否则只挖 1x1。
            sp.setShiftKeyDown(false);
            sp.getInventory().setItem(0, new net.minecraft.world.item.ItemStack(excavator));
            sp.getInventory().setSelectedSlot(0);

            BlockPos center = BlockPos.containing(sp.getX() + 2, sp.getY() + 1, sp.getZ());
            Block dirtBlock = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                    .getValue(net.minecraft.resources.Identifier.parse("minecraft:dirt"));
            BlockState dirt = dirtBlock.defaultBlockState();
            // 面朝 +X 时，命中面是东/西，3x3 落在 YZ 平面（x 不变）。
            // 注意必须用铲子可挖的方块：ExcavatorItem.mineBlock 会先检查
            // BlockTags.MINEABLE_WITH_SHOVEL，石头不在此列，只会掉 1 格。
            // 整块 3x3x3 都铺土，避免命中面判断偏差导致"只填错平面"。
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        level.setBlockAndUpdate(center.offset(dx, dy, dz), dirt);
                    }
                }
            }

            // 当前加载器的 @Inject 只传目标实例，不传 BlockPos；事件桥从
            // destroyBlock 路径上已有的 destroyPos 字段取位置。直接调用
            // destroyBlock 时先手动补上这个字段。
            java.lang.reflect.Field destroyPos =
                    net.minecraft.server.level.ServerPlayerGameMode.class
                            .getDeclaredField("destroyPos");
            destroyPos.setAccessible(true);
            destroyPos.set(sp.gameMode, center);

            // 创意模式下 ServerPlayerGameMode.destroyBlock 会在
            // preventsBlockDrops() 处提前 return，根本不会调用 ItemStack.mineBlock。
            // 3x3 是 Item.mineBlock 里的逻辑，所以测试必须临时切生存。
            net.minecraft.world.level.GameType previousMode = sp.gameMode();
            sp.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);

            boolean broken = sp.gameMode.destroyBlock(center);
            int air = 0;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (level.getBlockState(center.offset(0, dy, dz)).isAir()) {
                        air++;
                    }
                }
            }
            int airAll = 0;
            int dirtLeft = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        BlockState now = level.getBlockState(center.offset(dx, dy, dz));
                        if (now.isAir()) {
                            airAll++;
                        }
                        if (now.is(dirtBlock)) {
                            dirtLeft++;
                        }
                    }
                }
            }
            sp.setGameMode(previousMode);
            System.out.println("[community] excavator destroyBlock=" + broken
                    + ", 3x3 air=" + air + "/9, 3x3x3 air=" + airAll + "/27"
                    + ", dirtLeft=" + dirtLeft + "/27, center=" + center
                    + ", itemClass=" + sp.getMainHandItem().getItem().getClass().getName());

            // 取消语义验收：重新铺满泥土，挂上 cancel 探针后再挖一次。
            // BEFORE 监听器返回 false -> FabricEventBridge 调 ci.cancel()
            // -> HEAD 注入点跳过整个 destroyBlock 并返回 false。
            String cancelFlag = System.getProperty("mcbridge.event.cancel");
            if ("1".equals(cancelFlag) || Boolean.parseBoolean(cancelFlag)) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            level.setBlockAndUpdate(center.offset(dx, dy, dz), dirt);
                        }
                    }
                }
                destroyPos.set(sp.gameMode, center);
                System.setProperty("mcbridge.event.cancel.phase", "cancel");
                boolean cancelBroken = sp.gameMode.destroyBlock(center);
                System.clearProperty("mcbridge.event.cancel.phase");
                int cancelAir = 0;
                int cancelDirt = 0;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            BlockState now = level.getBlockState(center.offset(dx, dy, dz));
                            if (now.isAir()) {
                                cancelAir++;
                            }
                            if (now.is(dirtBlock)) {
                                cancelDirt++;
                            }
                        }
                    }
                }
                System.out.println("[community] excavator cancel destroyBlock=" + cancelBroken
                        + ", 3x3 air=" + cancelAir + "/9, dirtLeft=" + cancelDirt + "/27");
            }
        } catch (Throwable t) {
            System.out.println("[community] excavator test failed: " + t);
            t.printStackTrace();
        }
    }
}

