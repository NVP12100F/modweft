package mcbridge.meta;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Phase 4 differential probe.
 *
 * <p>Runs the same physical mods directory through the embedded Fabric and FML
 * adapters, classifies every jar by the metadata it advertises, and emits a
 * machine-readable report.  This is the loader-side half of the Phase 4
 * comparison; the game-side half is the launch log + screenshots.</p>
 *
 * <pre>
 * java -cp out/jars/mcbridge-meta.jar \
 *   -Dmcbridge.fabric.adapter.jar=out/jars/mcbridge-fabric-adapter.jar \
 *   -Dmcbridge.neoforge.adapter.jar=out/jars/mcbridge-neoforge-adapter.jar \
 *   -Dmcbridge.project.dir=. \
 *   mcbridge.meta.DifferentialProbe &lt;gameDir&gt; &lt;modsDir&gt; &lt;gameJar&gt; &lt;out.json&gt;
 * </pre>
 */
public final class DifferentialProbe {
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"");
    private static final Pattern FABRIC_ID = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern TOML_MOD_ID = Pattern.compile("(?m)^\\s*modId\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern FABRIC_MIXINS = Pattern.compile("\"mixins\"\\s*:\\s*\\[([^\\]]*)\\]", Pattern.DOTALL);
    private static final Pattern TOML_MIXINS = Pattern.compile("(?m)^\\s*mixinConfigs\\s*=\\s*\\[([^\\]]*)\\]", Pattern.DOTALL);
    private static final Pattern TOML_MIXIN_SINGLE = Pattern.compile("(?m)^\\s*mixinConfigs\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_MIXIN_CONFIG = Pattern.compile("(?m)^\\s*config\\s*=\\s*\"([^\"]+)\"");
    private static final Set<String> NON_JAR_MOD_IDS = Set.of("minecraft", "java", "fabricloader", "mixinextras");

    private DifferentialProbe() { }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: DifferentialProbe <gameDir> <modsDir> <gameJar> [out.json]");
            System.exit(2);
        }
        Path gameDir = Path.of(args[0]).toAbsolutePath();
        Path modsDir = Path.of(args[1]).toAbsolutePath();
        Path gameJar = Path.of(args[2]).toAbsolutePath();
        Path outJson = args.length >= 4 ? Path.of(args[3]).toAbsolutePath() : null;

        List<JarInfo> jars = scanJars(modsDir);
        List<String> fabricErrors = new ArrayList<>();
        List<String> neoErrors = new ArrayList<>();

        Map<String, Object> fabric = new LinkedHashMap<>();
        Map<String, Object> neo = new LinkedHashMap<>();

        FabricAdapter fabricAdapter = FabricAdapter.create(gameDir);
        try {
            List<Path> classpath = new ArrayList<>();
            for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
                if (!entry.isBlank()) classpath.add(Path.of(entry).toAbsolutePath());
            }
            fabricAdapter.discover(gameDir, modsDir, gameJar, classpath);
            FabricBridge bridge = fabricAdapter.bridge();
            List<String> allIds = new ArrayList<>(bridge.modIds());
            List<String> actualIds = new ArrayList<>(allIds);
            actualIds.removeAll(NON_JAR_MOD_IDS);

            Map<String, List<String>> mixins = new LinkedHashMap<>(bridge.mixinConfigsByMod());
            fabric.put("modCount", bridge.modCount());
            fabric.put("modIds", allIds);
            fabric.put("actualModIds", actualIds);
            fabric.put("namespace", bridge.runtimeNamespace());
            fabric.put("mainEntrypoints", bridge.entrypointCount("main"));
            fabric.put("clientEntrypoints", bridge.entrypointCount("client"));
            fabric.put("mixinConfigsByMod", mixins);
            fabric.put("mixinConfigCount", mixins.values().stream().mapToInt(List::size).sum());
        } catch (Throwable t) {
            fabricErrors.add(describe(t));
            fabric.put("error", describe(t));
        } finally {
            try {
                fabricAdapter.close();
            } catch (Throwable t) {
                fabricErrors.add("close: " + describe(t));
            }
        }

        NeoForgeAdapter neoAdapter = NeoForgeAdapter.create(gameDir);
        try {
            neoAdapter.discover(modsDir);
            NeoForgeBridge bridge = neoAdapter.bridge();
            List<String> ids = new ArrayList<>(bridge.modIds());
            List<String> mixinPairs = new ArrayList<>();
            for (NeoForgeBridge.MixinConfig config : bridge.mixinConfigs()) {
                mixinPairs.add(config.modId() + ":" + config.config());
            }
            neo.put("modCount", bridge.modCount());
            neo.put("modIds", ids);
            neo.put("modListSize", bridge.modListSize());
            neo.put("mixinConfigCount", bridge.mixinConfigCount());
            neo.put("mixinConfigs", mixinPairs);
            neo.put("accessTransformerRules", bridge.accessTransformerRules());
            neo.put("errors", bridge.errors());
        } catch (Throwable t) {
            neoErrors.add(describe(t));
            neo.put("error", describe(t));
        } finally {
            try {
                neoAdapter.close();
            } catch (Throwable t) {
                neoErrors.add("close: " + describe(t));
            }
        }

        Map<String, Object> checks = checks(jars, fabric, neo, fabricErrors, neoErrors);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("phase", 4);
        report.put("gameDir", gameDir.toString());
        report.put("modsDir", modsDir.toString());
        report.put("gameJar", gameJar.toString());
        report.put("jars", jars.stream().map(JarInfo::toMap).toList());
        report.put("fabric", fabric);
        report.put("neoforge", neo);
        report.put("checks", checks);

        String json = toJson(report);
        System.out.println(json);
        if (outJson != null) {
            Files.createDirectories(outJson.getParent());
            Files.writeString(outJson, json, StandardCharsets.UTF_8);
            System.out.println("DIFFERENTIAL_REPORT " + outJson);
        }
    }

    private static Map<String, Object> checks(List<JarInfo> jars, Map<String, Object> fabric,
                                              Map<String, Object> neo, List<String> fabricErrors,
                                              List<String> neoErrors) {
        Map<String, Object> checks = new LinkedHashMap<>();
        Set<String> fabricIds = new LinkedHashSet<>(intList(fabric.get("modIds")));
        Set<String> neoIds = new LinkedHashSet<>(intList(neo.get("modIds")));
        int merged = 0;
        int fabricOnly = 0;
        int neoOnly = 0;
        int unclaimed = 0;
        int claimedTwice = 0;
        for (JarInfo jar : jars) {
            jar.claimedByFabric = jar.fabricIds.stream().anyMatch(fabricIds::contains);
            jar.claimedByNeo = jar.neoIds.stream().anyMatch(neoIds::contains);
            if (jar.fabricMeta && jar.neoMeta) merged++;
            else if (jar.fabricMeta) fabricOnly++;
            else if (jar.neoMeta) neoOnly++;
            else unclaimed++;
            if (jar.claimedByFabric && jar.claimedByNeo) claimedTwice++;
        }
        checks.put("jarsTotal", jars.size());
        checks.put("mergedJars", merged);
        checks.put("fabricOnlyJars", fabricOnly);
        checks.put("neoOnlyJars", neoOnly);
        checks.put("unclaimedJars", unclaimed);
        checks.put("claimedByBothJars", claimedTwice);
        checks.put("allJarsClaimed", unclaimed == 0);
        checks.put("mergedRoutedToNeoOnly", merged == 0 || claimedTwice == 0);
        checks.put("fabricAdapterOk", fabricErrors.isEmpty());
        checks.put("neoforgeAdapterOk", neoErrors.isEmpty());
        checks.put("fabricErrors", fabricErrors);
        checks.put("neoforgeErrors", neoErrors);

        int fabricActual = intList(fabric.get("actualModIds")).size();
        int neoActual = intList(neo.get("modIds")).size();
        checks.put("fabricActualMods", fabricActual);
        checks.put("neoforgeActualMods", neoActual);
        checks.put("fabricExpectedActualMods", fabricOnly);
        checks.put("neoforgeExpectedActualMods", neoOnly + merged);
        checks.put("fabricMatchesExpected", fabricActual == fabricOnly);
        checks.put("neoforgeMatchesExpected", neoActual == neoOnly + merged);

        Set<String> overlap = new LinkedHashSet<>(intList(fabric.get("actualModIds")));
        overlap.retainAll(intList(neo.get("modIds")));
        checks.put("overlappingModIds", new ArrayList<>(overlap));
        checks.put("noCrossAdapterDuplicates", overlap.isEmpty());

        int fabricMixins = intValue(fabric.get("mixinConfigCount"));
        int neoMixins = intValue(neo.get("mixinConfigCount"));
        checks.put("fabricMixinConfigs", fabricMixins);
        checks.put("neoforgeMixinConfigs", neoMixins);
        checks.put("mixinConfigsDiscovered", fabricMixins + neoMixins > 0 || jars.isEmpty());

        boolean pass = unclaimed == 0
                && claimedTwice == 0
                && fabricErrors.isEmpty()
                && neoErrors.isEmpty()
                && fabricActual == fabricOnly
                && neoActual == neoOnly + merged
                && overlap.isEmpty();
        checks.put("pass", pass);
        return checks;
    }

    private static List<JarInfo> scanJars(Path modsDir) throws IOException {
        List<JarInfo> jars = new ArrayList<>();
        if (!Files.isDirectory(modsDir)) return jars;
        try (Stream<Path> stream = Files.list(modsDir)) {
            for (Path path : stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted().toList()) {
                jars.add(JarInfo.read(path));
            }
        }
        return jars;
    }

    private static List<String> tomlModIds(String text) {
        List<String> ids = new ArrayList<>();
        boolean inMods = false;
        boolean sawModsSection = false;
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[[") && trimmed.endsWith("]]")) {
                inMods = trimmed.equals("[[mods]]");
                if (inMods) sawModsSection = true;
                continue;
            }
            if ((inMods || !sawModsSection) && trimmed.startsWith("modId")) {
                Matcher matcher = TOML_MOD_ID.matcher(line);
                if (matcher.find() && !ids.contains(matcher.group(1))) ids.add(matcher.group(1));
            }
            if (!sawModsSection && !ids.isEmpty()) break;
        }
        return ids;
    }

    private static String describe(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return t.getClass().getName() + ": " + t.getMessage() + (root != t ? " <- " + root : "");
    }

    private static List<String> intList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) if (item != null) result.add(item.toString());
        }
        return result;
    }

    private static int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) digest.update(buffer, 0, read);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : digest.digest()) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    private static final class JarInfo {
        final String name;
        final long size;
        final String sha256;
        final boolean fabricMeta;
        final boolean neoMeta;
        final List<String> fabricIds;
        final List<String> neoIds;
        final List<String> fabricMixins;
        final List<String> neoMixins;
        boolean claimedByFabric;
        boolean claimedByNeo;

        JarInfo(String name, long size, String sha256, boolean fabricMeta, boolean neoMeta,
                List<String> fabricIds, List<String> neoIds, List<String> fabricMixins, List<String> neoMixins) {
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
            this.fabricMeta = fabricMeta;
            this.neoMeta = neoMeta;
            this.fabricIds = fabricIds;
            this.neoIds = neoIds;
            this.fabricMixins = fabricMixins;
            this.neoMixins = neoMixins;
        }

        static JarInfo read(Path path) throws IOException {
            boolean fabric = false;
            boolean neo = false;
            List<String> fabricIds = new ArrayList<>();
            List<String> neoIds = new ArrayList<>();
            List<String> fabricMixins = new ArrayList<>();
            List<String> neoMixins = new ArrayList<>();
            try (JarFile jar = new JarFile(path.toFile())) {
                JarEntry fabricEntry = jar.getJarEntry("fabric.mod.json");
                if (fabricEntry != null) {
                    fabric = true;
                    String text = read(jar, fabricEntry);
                    Matcher id = FABRIC_ID.matcher(text);
                    if (id.find()) fabricIds.add(id.group(1));
                    Matcher mixins = FABRIC_MIXINS.matcher(text);
                    if (mixins.find()) fabricMixins.addAll(quoted(mixins.group(1)));
                }
                for (String meta : List.of("META-INF/neoforge.mods.toml", "META-INF/mods.toml")) {
                    JarEntry entry = jar.getJarEntry(meta);
                    if (entry == null) continue;
                    neo = true;
                    String text = read(jar, entry);
                    for (String id : tomlModIds(text)) if (!neoIds.contains(id)) neoIds.add(id);
                    Matcher mixins = TOML_MIXINS.matcher(text);
                    if (mixins.find()) neoMixins.addAll(quoted(mixins.group(1)));
                    else {
                        Matcher single = TOML_MIXIN_SINGLE.matcher(text);
                        if (single.find()) neoMixins.add(single.group(1));
                        else {
                            Matcher table = TOML_MIXIN_CONFIG.matcher(text);
                            while (table.find()) neoMixins.add(table.group(1));
                        }
                    }
                    break;
                }
            }
            return new JarInfo(path.getFileName().toString(), Files.size(path), sha256(path),
                    fabric, neo, fabricIds, neoIds, fabricMixins, neoMixins);
        }

        private static String read(JarFile jar, JarEntry entry) throws IOException {
            try (InputStream in = jar.getInputStream(entry)) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }

        private static List<String> quoted(String text) {
            List<String> result = new ArrayList<>();
            Matcher matcher = QUOTED.matcher(text);
            while (matcher.find()) result.add(matcher.group(1));
            return result;
        }

        String classification() {
            if (fabricMeta && neoMeta) return "merged";
            if (fabricMeta) return "fabric-only";
            if (neoMeta) return "neo-only";
            return "unclaimed";
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("size", size);
            map.put("sha256", sha256);
            map.put("classification", classification());
            map.put("fabricMeta", fabricMeta);
            map.put("neoMeta", neoMeta);
            map.put("fabricIds", fabricIds);
            map.put("neoIds", neoIds);
            map.put("fabricMixinConfigs", fabricMixins);
            map.put("neoMixinConfigs", neoMixins);
            return map;
        }
    }

    private static String toJson(Object value) {
        StringBuilder sb = new StringBuilder();
        writeJson(sb, value, 0);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeJson(StringBuilder sb, Object value, int indent) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String string) {
            sb.append('"').append(escape(string)).append('"');
        } else if (value instanceof Number || value instanceof Boolean) {
            sb.append(value);
        } else if (value instanceof Map<?, ?> map) {
            sb.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                pad(sb, indent + 1);
                sb.append('"').append(escape(String.valueOf(entry.getKey()))).append("\": ");
                writeJson(sb, entry.getValue(), indent + 1);
                if (++i < map.size()) sb.append(',');
                sb.append('\n');
            }
            pad(sb, indent);
            sb.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            sb.append("[\n");
            int i = 0;
            int size = 0;
            for (Object ignored : iterable) size++;
            for (Object item : iterable) {
                pad(sb, indent + 1);
                writeJson(sb, item, indent + 1);
                if (++i < size) sb.append(',');
                sb.append('\n');
            }
            pad(sb, indent);
            sb.append(']');
        } else {
            sb.append('"').append(escape(value.toString())).append('"');
        }
    }

    private static void pad(StringBuilder sb, int indent) {
        sb.append("  ".repeat(Math.max(0, indent)));
    }

    private static String escape(String value) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
