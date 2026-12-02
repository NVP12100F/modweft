package mcbridge.agent;

/** @Redirect 被改写后的调用点最终落到这里：receiver + 原参数，返回处理方法的返回值。 */
public interface RedirectHook {
    Object apply(Object receiver, Object[] args);

    default Object apply(Object receiver) {
        return apply(receiver, EMPTY);
    }

    /** 静态目标调用：没有 receiver，参数从 0 开始。 */
    default Object applyStatic(Object[] args) {
        return apply(null, args);
    }

    /** @ModifyArg：只替换 args[index]，默认原样返回。 */
    default Object applyArg(Object[] args, int index) {
        return index >= 0 && index < args.length ? args[index] : null;
    }

    Object[] EMPTY = new Object[0];
}
