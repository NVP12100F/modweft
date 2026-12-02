package mcbridge.mixinsim;

/**
 * 扮演 Mixin 的 IMixinTransformer 背后的服务。
 *
 * 真实世界里这是 MixinServiceKnot / MixinServiceModLauncher，
 * 两家各自实现一份，都想要"全局唯一的那个"。
 */
public interface MixinService {

    /** 返回 null 表示跳过（真实 Mixin 在注入点匹配不上时就是安静地什么都不做）。 */
    byte[] transform(String className, byte[] bytes);
}
