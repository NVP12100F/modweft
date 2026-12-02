package example.mixinmod.mixin;

/**
 * 一个平凡的目标类，专门给 @Shadow / @At("RETURN") 当靶子。
 * 它有实例字段 value，bump() 改它，read() 只有一条 return。
 */
public class ProbeTarget {
    public int value = 7;

    public void bump() {
        value = value + 1;
    }

    public int read() {
        return value;
    }

    /** 独立的字段读取，专给 @Redirect(FIELD) 用；read() 的金标准断言不受影响。 */
    public int rawValue() {
        return value;
    }

    /** 一条真实的方法调用，专门给 @Redirect 当靶子（无参，返回 int）。 */
    public int composed() {
        return read();
    }

    /** 三条 return，专门验证 @At("RETURN") 不再是"只支持单 return"。 */
    public int pick(int x) {
        if (x > 0) {
            return 1;
        }
        if (x < 0) {
            return -1;
        }
        return 0;
    }

    /** 带参数的调用，专门验证 @Redirect 的参数装箱桥。 */
    public int add(int a, int b) {
        return a + b;
    }

    public int sum() {
        return add(3, 4);
    }

    /** 专给 @ModifyArg 用：第一个参数会被改成 13，原方法算出 17。 */
    public int adjusted() {
        return add(3, 4);
    }

    /** 静态调用，专门验证静态 @Redirect 桥（没有 receiver）。 */
    public static int mul(int a, int b) {
        return a * b;
    }

    public int staticSum() {
        return mul(3, 4);
    }

    /** 静态调用 + @ModifyArg：第一个参数 3 会被改成 30，原方法算出 120。 */
    public int staticAdjusted() {
        return mul(3, 4);
    }

    /** 同一个方法里两次调用 read()，专门验证 @At(INVOKE, ordinal=1)。 */
    public int twice() {
        return read() + read();
    }

    /** @Shadow 方法的两个靶子：无参、带参，且自身不带任何注入，避免递归。 */
    public int plain() {
        return 7;
    }

    public int plainAdd(int x) {
        return x + 1;
    }

    /** 可取消 HEAD 的靶子：如果没被跳过，会先把 value 加 1000，再返回 5。 */
    public int cancelable() {
        value += 1000;
        return 5;
    }

    /** CallbackInfoReturnable 演示：HEAD 取消并直接返回指定值，原方法体不应执行。 */
    public int returnable() {
        value += 2000;
        return 9;
    }

    /** 引用返回类型：验证 checkcast 路径。 */
    public String returnableString() {
        value += 3000;
        return "orig";
    }

    /** boolean 返回类型：验证 takeReturnValueZ 路径。 */
    public boolean returnableBool() {
        value += 4000;
        return true;
    }

    /** @Redirect(FIELD) 写路径：原方法里的 putfield 会被换成桥。 */
    public void set(int v) {
        value = v;
    }

    /** static @Shadow 方法的目标：没有实例，只能按类名转发。 */
    public static int plainStatic() {
        return 11;
    }

    public static int plainStaticAdd(int x) {
        return x + 2;
    }
}
