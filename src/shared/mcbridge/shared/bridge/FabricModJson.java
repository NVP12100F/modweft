package mcbridge.shared.bridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import mcbridge.shared.json.Json;

/**
 * fabric.mod.json 的类型化视图。
 *
 * 只提取桥接真正需要的字段。读不懂的字段一律忽略而不是抛异常——
 * 真实模组里 schemaVersion 有写成字符串的，depends 有写成数组的，
 * 解析器必须比规范更宽容。
 */
public final class FabricModJson {

    public final String id;
    public final String version;
    public final String name;
    public final String description;
    public final String environment;
    public final Map<String, List<String>> entrypoints;
    public final Map<String, String> depends;
    public final List<String> mixins;
    public final String raw;

    private FabricModJson(String id, String version, String name, String description,
                          String environment, Map<String, List<String>> entrypoints,
                          Map<String, String> depends, List<String> mixins, String raw) {
        this.id = id;
        this.version = version;
        this.name = name;
        this.description = description;
        this.environment = environment;
        this.entrypoints = entrypoints;
        this.depends = depends;
        this.mixins = mixins;
        this.raw = raw;
    }

    @SuppressWarnings("unchecked")
    public static FabricModJson parse(String json) {
        Map<String, Object> root = Json.parseObject(json);

        String id = asString(root.get("id"), "");
        String version = asString(root.get("version"), "0.0.0");
        String name = asString(root.get("name"), id);
        String description = asString(root.get("description"), "");
        String environment = asString(root.get("environment"), "*");

        Map<String, List<String>> entrypoints = new LinkedHashMap<>();
        Object eps = root.get("entrypoints");
        if (eps instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) eps).entrySet()) {
                entrypoints.put(e.getKey(), flattenStrings(e.getValue()));
            }
        }

        Map<String, String> depends = new LinkedHashMap<>();
        Object deps = root.get("depends");
        if (deps instanceof Map) {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) deps).entrySet()) {
                List<String> specs = flattenStrings(e.getValue());
                // 数组形式表示"满足任意一个即可"
                depends.put(e.getKey(), specs.isEmpty() ? "*" : String.join(" || ", specs));
            }
        }

        return new FabricModJson(id, version, name, description, environment,
                entrypoints, depends, flattenStrings(root.get("mixins")), json);
    }

    private static List<String> flattenStrings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof String) {
            out.add((String) value);
        } else if (value instanceof List) {
            for (Object item : (List<Object>) value) {
                if (item instanceof String) {
                    out.add((String) item);
                }
            }
        }
        return out;
    }

    private static String asString(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof String) {
            return (String) value;
        }
        if (value instanceof Double) {
            // schemaVersion 有时被写成数字，name 偶尔也是数字
            double d = (Double) value;
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return String.valueOf(value);
    }
}
