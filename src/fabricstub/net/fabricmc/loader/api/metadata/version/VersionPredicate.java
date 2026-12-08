package net.fabricmc.loader.api.metadata.version;

import net.fabricmc.loader.api.SemanticVersion;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Fabric Loader 的版本谓词接口。TACZ 的枪包会拿 gunpack_info.json 里的
 * version 字段来构造它，再测试当前 ModWeft 版本是否满足。
 *
 * <p>这里实现常见的比较符、空格 AND、|| OR、^ 与 ~；不追求覆盖
 * Fabric 解析器的全部边界语法，但足以让枪包发现流程继续。
 */
public interface VersionPredicate extends Predicate<Version> {

    static VersionPredicate parse(String predicate) throws VersionParsingException {
        if (predicate == null || predicate.isBlank()) {
            return version -> true;
        }
        String text = predicate.trim();
        if (text.equals("*") || text.equalsIgnoreCase("any")) {
            return version -> true;
        }

        List<List<Predicate<Version>>> alternatives = new ArrayList<>();
        for (String orPart : text.split("\\|\\|")) {
            List<Predicate<Version>> all = new ArrayList<>();
            for (String term : orPart.trim().split("\\s+")) {
                if (!term.isBlank()) {
                    all.add(parseTerm(term));
                }
            }
            if (all.isEmpty()) {
                all.add(version -> true);
            }
            alternatives.add(all);
        }
        return version -> {
            for (List<Predicate<Version>> all : alternatives) {
                boolean matched = true;
                for (Predicate<Version> term : all) {
                    if (!term.test(version)) {
                        matched = false;
                        break;
                    }
                }
                if (matched) {
                    return true;
                }
            }
            return false;
        };
    }

    private static Predicate<Version> parseTerm(String term) throws VersionParsingException {
        String op = "";
        String value = term;
        for (String candidate : new String[]{">=", "<=", "==", ">", "<", "=", "^", "~"}) {
            if (term.startsWith(candidate)) {
                op = candidate;
                value = term.substring(candidate.length()).trim();
                break;
            }
        }
        if (value.isEmpty() || value.equals("*")) {
            return version -> true;
        }
        Version target = SemanticVersion.parse(value);
        switch (op) {
            case ">=":
                return version -> version.compareTo(target) >= 0;
            case "<=":
                return version -> version.compareTo(target) <= 0;
            case ">":
                return version -> version.compareTo(target) > 0;
            case "<":
                return version -> version.compareTo(target) < 0;
            case "^":
                final int[] caretParts = numericParts(value);
                final Version caretUpper = upperBound(caretParts, 0);
                return version -> version.compareTo(target) >= 0 && version.compareTo(caretUpper) < 0;
            case "~":
                final int[] tildeParts = numericParts(value);
                final Version tildeUpper = upperBound(tildeParts, 1);
                return version -> version.compareTo(target) >= 0 && version.compareTo(tildeUpper) < 0;
            case "=":
            case "==":
            default:
                return version -> version.compareTo(target) == 0;
        }
    }

    private static int[] numericParts(String value) {
        String core = value.split("[-+]")[0];
        String[] parts = core.split("\\.");
        int[] out = new int[3];
        for (int i = 0; i < Math.min(parts.length, 3); i++) {
            try {
                out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9].*$", ""));
            } catch (NumberFormatException ignored) {
                out[i] = 0;
            }
        }
        return out;
    }

    private static Version upperBound(int[] parts, int bumpIndex) throws VersionParsingException {
        int[] upper = parts.clone();
        upper[bumpIndex]++;
        for (int i = bumpIndex + 1; i < upper.length; i++) {
            upper[i] = 0;
        }
        return SemanticVersion.parse(upper[0] + "." + upper[1] + "." + upper[2]);
    }
}
