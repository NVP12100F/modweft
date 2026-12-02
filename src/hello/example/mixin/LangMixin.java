package example.mixin;

import net.minecraft.locale.Language;

/**
 * 挂在 LanguageManager#onResourceManagerReload 的尾部。
 *
 * 为什么不能挂在 Minecraft#run 开头：那时 Language 还是 classpath 上那份
 * 默认实例（Language$1），ClientLanguage 要到这个 reload 监听器跑完才被
 * Language.inject() 换进去。所以语言键在 run() 开头查必然全是 false ——
 * 那不是没加载，是时机太早。
 */
public final class LangMixin {

    private LangMixin() {}

    public static void afterLanguageReload() {
        try {
            Language lang = Language.getInstance();
            System.out.println("[hello] lang instance after reload = "
                    + lang.getClass().getName());
            System.out.println("[hello] lang     stone -> " + lang.getOrDefault("stone"));
            for (String key : new String[]{
                    "item.hello.init_item", "item.hello.test_item",
                    "item.forgeish.gold_item", "item.standard.star_item",
                    "block.hello.init_block", "itemGroup.hello.tab"}) {
                System.out.println("[hello] lang     " + key + " -> "
                        + lang.has(key) + " (" + lang.getOrDefault(key) + ")");
            }
        } catch (Throwable t) {
            System.out.println("[hello] lang probe failed: " + t);
        }
    }
}
