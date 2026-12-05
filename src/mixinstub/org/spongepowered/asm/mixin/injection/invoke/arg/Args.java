package org.spongepowered.asm.mixin.injection.invoke.arg;

/** 编译期桩：@ModifyArgs 处理器的参数。运行时由真实 Mixin 提供。 */
public class Args {
    public Object get(int index) {
        throw new UnsupportedOperationException("stub");
    }

    public <T> T get(int index, Class<T> type) {
        throw new UnsupportedOperationException("stub");
    }

    public void set(int index, Object value) {
        throw new UnsupportedOperationException("stub");
    }

    public int size() {
        throw new UnsupportedOperationException("stub");
    }
}
