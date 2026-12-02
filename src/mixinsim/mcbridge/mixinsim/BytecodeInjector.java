package mcbridge.mixinsim;

import mcbridge.bridgemap.ClassFile;
import mcbridge.shared.ClassTransformer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 真的往字节码里插指令，而不是换常量。
 *
 * 注入序列固定为：
 *   ldc_w    "injected-by-XXX"                    ; 推入一个字符串
 *   invokestatic mcbridge/shared/Game.record      ; 消费掉它，记一笔
 *
 * 选这条序列的原因：
 *   1. 栈深净变化为 0（一推一消），不会破坏原有栈平衡
 *   2. 不产生任何分支目标，所以 StackMapTable 只需要平移第一个帧
 *   3. 效果可观测——返回值不变，但副作用出现了，这比"常量被换了"硬得多
 */
public final class BytecodeInjector implements ClassTransformer {

    private static final String RECORD_OWNER = "mcbridge/shared/Game";
    private static final String RECORD_NAME = "record";
    private static final String RECORD_DESC = "(Ljava/lang/String;)V";

    private final String targetClass;
    private final List<Plan> plans = new ArrayList<>();

    public BytecodeInjector(String targetClass) {
        this.targetClass = targetClass;
    }

    public void plan(String method, String descriptor, String marker) {
        plans.add(new Plan(method, descriptor, marker));
    }

    public int planCount() {
        return plans.size();
    }

    @Override
    public byte[] transform(String className, byte[] original) {
        if (!targetClass.equals(className)) {
            return null;
        }
        byte[] current = original;
        try {
            for (Plan plan : plans) {
                ClassFile cf = ClassFile.parse(current);
                byte[] out = cf.injectHead(plan.method, plan.descriptor, plan.marker,
                        RECORD_OWNER, RECORD_NAME, RECORD_DESC);
                if (out == null) {
                    // 目标方法不在这个类里：报出来，别静默
                    throw new IllegalStateException(
                            "注入目标不存在: " + targetClass + "." + plan.method + plan.descriptor);
                }
                current = out;
            }
            return current;
        } catch (IOException e) {
            throw new IllegalStateException("字节码注入失败: " + targetClass, e);
        }
    }

    private static final class Plan {
        final String method;
        final String descriptor;
        final String marker;

        Plan(String method, String descriptor, String marker) {
            this.method = method;
            this.descriptor = descriptor;
            this.marker = marker;
        }
    }
}
