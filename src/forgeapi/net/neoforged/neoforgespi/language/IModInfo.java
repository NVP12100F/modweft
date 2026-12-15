package net.neoforged.neoforgespi.language;

import java.util.Map;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/**
 * 模组元信息。ModWeft 只保留模组最常读的几项：
 * id、显示名、描述、版本、命名空间、自定义属性。
 *
 * 真实接口还有 getOwningFile() / getLoader() / getDependencies() 等，
 * 那些要么依赖 FML 的模块系统，要么在我们这里恒为空，先不声明：
 * 模组不调用就不会解析，调用了才抛 NoSuchMethodError，比返回假数据好定位。
 */
public interface IModInfo {
    String getModId();

    String getDisplayName();

    String getDescription();

    ArtifactVersion getVersion();

    String getNamespace();

    Map<String, Object> getModProperties();
}