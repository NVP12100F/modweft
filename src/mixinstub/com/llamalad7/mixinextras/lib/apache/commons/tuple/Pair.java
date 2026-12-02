package com.llamalad7.mixinextras.lib.apache.commons.tuple;

/** 最小 Pair 桩：暮色森林世界生成用它做 (x,y) 坐标对。 */
public class Pair<L, R> {
    private final L left;
    private final R right;

    private Pair(L left, R right) {
        this.left = left;
        this.right = right;
    }

    public static <L, R> Pair<L, R> of(L left, R right) {
        return new Pair<>(left, right);
    }

    public L getLeft() {
        return left;
    }

    public R getRight() {
        return right;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Pair<?, ?> p)) return false;
        return java.util.Objects.equals(left, p.left) && java.util.Objects.equals(right, p.right);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hashCode(left) * 31 + java.util.Objects.hashCode(right);
    }

    @Override
    public String toString() {
        return "(" + left + "," + right + ")";
    }
}
