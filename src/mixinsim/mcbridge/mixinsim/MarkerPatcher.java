package mcbridge.mixinsim;

import mcbridge.bridgemap.ClassFile;

import java.io.IOException;

/**
 * 把"注入"落到字节码上：常量池里那个字符串常量就是注入点。
 *
 * 不插指令，只换常量——这是为了让实验能直接读出"谁注入了、注入了几个、
 * 按什么顺序排"，而不用反编译去看字节码。
 */
public final class MarkerPatcher {

    /** 注入点的原始值。 */
    public static final String SEED = "base";

    private MarkerPatcher() {
    }

    /**
     * 把常量池里的 SEED 换成 newValue。找不到就返回 null。
     *
     * 这个 null 正是真实 Mixin 最吓人的行为：注入点匹配不上时它不抛异常、
     * 不打日志，只是安静地跳过。第二个 mixin 在前一个已经改过的字节码上
     * 再找一次 "base" 当然找不到——于是它就这么消失了，日志干干净净。
     */
    public static byte[] inject(byte[] bytes, String newValue) {
        try {
            ClassFile cf = ClassFile.parse(bytes);
            for (int i = 1; i < cf.constantPoolCount(); i++) {
                if (SEED.equals(cf.utf8(i))) {
                    cf.setUtf8(i, newValue);
                    return cf.toBytes();
                }
            }
            return null;
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }
}
