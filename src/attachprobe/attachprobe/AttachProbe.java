package attachprobe;

import com.mojang.serialization.Codec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;

/**
 * Attachment 持久化探针。
 *
 * 在服务器起来后拿玩家实体做一轮"写 → 存 → 清 → 读"：
 *   1. 给玩家挂一个 persistent attachment，值 7
 *   2. 调 saveWithoutId，走 ModWeft 注入的存档钩子，把 attachment 写进 NBT
 *   3. 把值改成 -1，确认内存里真的变了
 *   4. 用刚写出的 NBT 调 load，走读档钩子，把值读回来
 *
 * 全程不重启进程，也不需要落盘等下一次启动。
 */
public final class AttachProbe implements ModInitializer {

    public static final AttachmentType<Integer> VISITS =
            AttachmentRegistry.createPersistent(Identifier.parse("attachprobe:visits"), Codec.INT);

    @Override
    public void onInitialize() {
        System.out.println("[attachprobe] onInitialize");
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);
    }

    private boolean done;

    private void onTick(MinecraftServer server) {
        if (done || server.getPlayerList().getPlayers().isEmpty()) {
            return;
        }
        done = true;
        try {
            Player player = server.getPlayerList().getPlayers().get(0);
            // 编译期看到的 Entity 没实现 AttachmentTarget，运行时才由 Agent 挂上。
            AttachmentTarget target = (AttachmentTarget) (Object) player;
            target.setAttached(VISITS, 7);

            TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            player.saveWithoutId(output);
            CompoundTag tag = output.buildResult();
            boolean inTag = tag.toString().contains("attachprobe:visits");
            System.out.println("[attachprobe] tag has attachment = " + inTag);

            target.setAttached(VISITS, -1);
            System.out.println("[attachprobe] after clear = " + target.getAttached(VISITS));

            ValueInput input = TagValueInput.create(
                    ProblemReporter.DISCARDING, server.registryAccess(), tag);
            player.load(input);
            int restored = target.getAttachedOrElse(VISITS, -999);
            System.out.println("[attachprobe] restored = " + restored);
            System.out.println("[attachprobe] result = "
                    + (inTag && restored == 7 ? "PASS" : "FAIL"));
        } catch (Throwable t) {
            System.out.println("[attachprobe] failed: " + t);
            t.printStackTrace(System.out);
        }
    }
}