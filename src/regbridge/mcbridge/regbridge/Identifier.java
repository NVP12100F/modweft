package mcbridge.regbridge;

/** namespace:path，Fabric 的 ResourceLocation 等价物。 */
public record Identifier(String namespace, String path) {

    public Identifier(String full) {
        this(full.substring(0, full.indexOf(':')), full.substring(full.indexOf(':') + 1));
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }
}
