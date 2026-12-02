package mcbridge.mixinsim;

/**
 * 一条 mixin 声明：往哪个类的哪个注入点，注入什么。
 *
 * 两种语义，和真实 Mixin 的注解一一对应：
 *   INJECT   —— 叠加型（@Inject）。同一个点允许多个，按 priority 排队执行
 *   REDIRECT —— 独占型（@Redirect / @Overwrite）。同一个点只允许一个，
 *               第二个注册时就会被拒，这正是"mixin 冲突"的来源
 */
public final class MixinDeclaration {

    public enum Kind { INJECT, REDIRECT }

    private final String owner;
    private final Kind kind;
    private final String target;
    private final String point;
    private final String marker;
    private final int priority;

    public MixinDeclaration(String owner, Kind kind, String target,
                            String point, String marker, int priority) {
        this.owner = owner;
        this.kind = kind;
        this.target = target;
        this.point = point;
        this.marker = marker;
        this.priority = priority;
    }

    public String owner() {
        return owner;
    }

    public Kind kind() {
        return kind;
    }

    public String target() {
        return target;
    }

    public String point() {
        return point;
    }

    public String marker() {
        return marker;
    }

    public int priority() {
        return priority;
    }

    /** 把注入点的当前值推进一格。 */
    public String apply(String current) {
        return kind == Kind.INJECT ? current + "|" + marker : marker;
    }

    @Override
    public String toString() {
        return owner + ":" + kind + "@" + target + "#" + point + "(p" + priority + ")";
    }
}
