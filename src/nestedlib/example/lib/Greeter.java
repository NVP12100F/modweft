package example.lib;

/** 这个类只存在于嵌套 jar 里，用来证明 jar-in-jar 真的进了 classpath。 */
public final class Greeter {

    private Greeter() {}

    public static String greet() {
        return "hello from nested jar";
    }
}
