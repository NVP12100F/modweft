package mcbridge.agent.mixin;

import com.llamalad7.mixinextras.utils.MixinInternals;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.ITargetClassContext;

import java.util.List;

/**
 * MixinExtras 0.5.4 的 FactoryRedirectWrapperMixinTransformer 仍按旧版
 * {@code @Redirect.at()} 的单值形式读取注解；Mixin 0.8.7 的 at() 是数组，
 * ASM 会把单元素数组读成 List，导致 ClassCastException。
 *
 * 这个扩展在 MixinExtras 的 preApply 之前，把单元素注解数组折叠成单个
 * AnnotationNode。Mixin 自己的 InjectionInfo 读取时会自动把单值重新包成
 * List，因此两种读取方式都兼容。
 */
public final class MixinAnnotationCompatExtension implements IExtension {

    @Override
    public boolean checkActive(MixinEnvironment environment) {
        return true;
    }

    @Override
    public void preApply(ITargetClassContext context) {
        for (com.llamalad7.mixinextras.lib.apache.commons.tuple.Pair<IMixinInfo, ClassNode> pair
                : MixinInternals.getMixinsFor(context)) {
            normalize(pair.getRight());
        }
    }

    private static void normalize(ClassNode node) {
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations == null) {
                continue;
            }
            for (AnnotationNode annotation : method.visibleAnnotations) {
                if (annotation.desc == null || !annotation.desc.startsWith("Lorg/spongepowered/asm/mixin/injection/")) {
                    continue;
                }
                foldSingle(annotation, "at");
                foldSingle(annotation, "constant");
            }
        }
    }

    private static void foldSingle(AnnotationNode annotation, String key) {
        if (annotation.values == null) {
            return;
        }
        for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
            if (!key.equals(annotation.values.get(i))) {
                continue;
            }
            Object value = annotation.values.get(i + 1);
            if (value instanceof List<?> list && list.size() == 1 && list.get(0) instanceof AnnotationNode) {
                annotation.values.set(i + 1, list.get(0));
            }
            return;
        }
    }

    @Override
    public void postApply(ITargetClassContext context) {
    }

    @Override
    public void export(MixinEnvironment env, String name, boolean force, ClassNode classNode) {
    }
}
