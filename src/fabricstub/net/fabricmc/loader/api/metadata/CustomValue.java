package net.fabricmc.loader.api.metadata;

/** 桩：fabric.mod.json 的 custom 值。ModMenu 只读 modmenu 配置。 */
public interface CustomValue {

    CvType getType();

    default String getAsString() {
        return null;
    }

    default CvObject getAsObject() {
        return null;
    }

    enum CvType {
        STRING,
        OBJECT,
        ARRAY,
        BOOLEAN,
        NUMBER,
        UNKNOWN
    }

    interface CvObject {
        CustomValue get(String key);
    }
}
