package mcbridge.neoforgeadapter;

import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import mcbridge.meta.NeoForgeBridge;

import net.neoforged.accesstransformer.api.AccessTransformerEngine;
import net.neoforged.fml.ModList;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModInfo;
import net.neoforged.fml.loading.moddiscovery.readers.JarModsDotTomlModFileReader;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

/**
 * Embedded FML metadata adapter.
 *
 * <p>This class runs inside a child loader with FML 12.0.17 and its parser
 * dependencies.  It uses FML's own JarContents/ModFile/JarModsDotToml reader
 * and ModList, so the discovered ids and dependency metadata are produced by
 * the same code as an official NeoForge install.  It deliberately does not
 * start FMLLoader, the module layer, or FML's Mixin bootstrap.
 */
public final class NeoForgeAdapterImpl implements NeoForgeBridge {
    private final List<ModFile> files = new ArrayList<>();
    private final List<JarContents> contents = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private final List<NeoForgeBridge.MixinConfig> mixins = new ArrayList<>();
    private URLClassLoader modLoader;
    private List<String> ids = List.of();
    private int modListSize;
    private int accessTransformerRules;
    private AccessTransformerEngine atEngine;

    @Override
    public void discover(Path modsDir) throws Exception {
        if (!Files.isDirectory(modsDir)) throw new IllegalArgumentException("not a directory: " + modsDir);
        try (Stream<Path> stream = Files.list(modsDir)) {
            for (Path jar : stream.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted().toList()) {
                try {
                    JarContents jarContents = JarContents.ofPath(jar);
                    contents.add(jarContents);
                    if (!jarContents.containsFile("META-INF/neoforge.mods.toml")) {
                        continue;
                    }
                    IModFile modFile = JarModsDotTomlModFileReader.createModFile(
                            jarContents, ModFileDiscoveryAttributes.DEFAULT);
                    if (modFile instanceof ModFile mf) {
                        files.add(mf);
                    }
                } catch (Throwable t) {
                    errors.add(jar.getFileName() + ": " + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            }
        }

        List<ModInfo> infos = new ArrayList<>();
        atEngine = AccessTransformerEngine.newEngine();
        for (ModFile file : files) {
            for (String at : file.getAccessTransformers()) {
                try (var in = file.getContents().openFile(at)) {
                    atEngine.loadAT(new InputStreamReader(in, StandardCharsets.UTF_8), at);
                    accessTransformerRules++;
                } catch (Throwable t) {
                    errors.add(file.getFileName() + " AT " + at + ": "
                            + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            }
            for (IModInfo info : file.getModInfos()) {
                if (info instanceof ModInfo mi) infos.add(mi);
            }
        }

        try {
            ModList list = ModList.of(files, infos);
            modListSize = list.getMods().size();
            ids = list.getMods().stream().map(IModInfo::getModId).sorted().toList();
        } catch (Throwable t) {
            errors.add("ModList.of: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            ids = infos.stream().map(IModInfo::getModId).sorted().toList();
        }

        if (!files.isEmpty()) {
            List<URL> urls = new ArrayList<>();
            for (ModFile file : files) urls.add(file.getFilePath().toUri().toURL());
            modLoader = new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader());
            for (ModFile file : files) {
                String owner = file.getModInfos().isEmpty()
                        ? file.getFileName() : file.getModInfos().get(0).getModId();
                for (var cfg : file.getMixinConfigs()) {
                    mixins.add(new NeoForgeBridge.MixinConfig(owner, cfg.config(),
                            file.getFilePath(), modLoader));
                }
            }
        }
    }

    @Override
    public int modCount() {
        return ids.size();
    }

    @Override
    public List<String> modIds() {
        return ids;
    }

    @Override
    public int modListSize() {
        return modListSize;
    }

    @Override
    public int mixinConfigCount() {
        return mixins.size();
    }

    @Override
    public List<NeoForgeBridge.MixinConfig> mixinConfigs() {
        return List.copyOf(mixins);
    }

    @Override
    public int accessTransformerRules() {
        return accessTransformerRules;
    }

    @Override
    public byte[] applyAccessTransformers(String className, byte[] bytes) throws Exception {
        if (atEngine == null) throw new IllegalStateException("AT engine not initialized");
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        boolean changed = atEngine.transform(node, Type.getObjectType(className));
        if (!changed) return bytes;
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    public List<String> errors() {
        return errors;
    }

    @Override
    public void close() {
        ModList.clear();
        if (modLoader != null) {
            try {
                modLoader.close();
            } catch (Exception ignored) {
            }
            modLoader = null;
        }
        for (JarContents content : contents) {
            try {
                content.close();
            } catch (Exception ignored) {
            }
        }
        contents.clear();
        files.clear();
    }
}
