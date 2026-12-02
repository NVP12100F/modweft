package mcbridge.shared.bridge;

/** 桥接过程中发现的问题。level 只有 error / warn / info 三档。 */
public final class ModIssue {

    public final String level;
    public final String code;
    public final String message;

    public ModIssue(String level, String code, String message) {
        this.level = level;
        this.code = code;
        this.message = message;
    }

    @Override
    public String toString() {
        return "[" + level + "] " + message;
    }
}
