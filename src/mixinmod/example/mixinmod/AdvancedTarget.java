package example.mixinmod;

/**
 * 真实 Mixin 的进阶语义测试目标：构造器注入、@ModifyVariable、
 * @ModifyConstant、@ModifyArgs、@Overwrite、@Accessor、@Invoker。
 */
public class AdvancedTarget {
    private int secret = 7;
    public int value;

    public AdvancedTarget(int initial) {
        this.value = initial;
    }

    public int overwritten() {
        return 1;
    }

    public int constantUser() {
        return 5 + value;
    }

    public int localUser(int input) {
        int x = input * 2;
        return x + 1;
    }

    public String join(String a, String b) {
        return Helper.join(a, b);
    }

    public int minUser() {
        return Math.min(8, 3);
    }

    public int maxUser() {
        return Math.max(3, 4);
    }

    private int hidden(int x) {
        return x * 3;
    }

    public int secret() {
        return secret;
    }

    public static final class Helper {
        private Helper() {
        }

        public static String join(String a, String b) {
            return a + b;
        }
    }
}
