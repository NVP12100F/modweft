package net.fabricmc.loader.api;

/**
 * 桩：Iris 的 {@code IrisFabricHelpers.compareVersions} 会调用
 * {@code SemanticVersion.parse(...)} 和 {@code compareTo(...)}。
 * 只实现数字段比较，够 Iris 的版本检查用。
 */
public interface SemanticVersion extends Version, Comparable<SemanticVersion> {

    static SemanticVersion parse(String value) throws VersionParsingException {
        if (value == null || value.isBlank()) {
            throw new VersionParsingException("empty version");
        }
        return new Simple(value);
    }

    final class Simple implements SemanticVersion {
        private final String value;

        Simple(String value) {
            this.value = value;
        }

        @Override
        public String getFriendlyString() {
            return value;
        }

        @Override
        public int compareTo(SemanticVersion other) {
            String[] a = value.split("[.\\-+]");
            String[] b = other.getFriendlyString().split("[.\\-+]");
            int n = Math.max(a.length, b.length);
            for (int i = 0; i < n; i++) {
                String x = i < a.length ? a[i] : "0";
                String y = i < b.length ? b[i] : "0";
                int c;
                try {
                    c = Integer.compare(Integer.parseInt(x), Integer.parseInt(y));
                } catch (NumberFormatException e) {
                    c = x.compareTo(y);
                }
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        }

        @Override
        public String toString() {
            return value;
        }
    }
}
