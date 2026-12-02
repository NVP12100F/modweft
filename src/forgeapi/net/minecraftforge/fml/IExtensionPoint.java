package net.minecraftforge.fml;

import java.util.function.BiPredicate;
import java.util.function.Supplier;

public interface IExtensionPoint {
    class DisplayTest implements IExtensionPoint {
        public static final java.util.function.Supplier<String> IGNORE_ALL_VERSION =
                () -> "IGNORE_ALL_VERSION";

        public DisplayTest(Supplier<String> version, BiPredicate<String, Boolean> test) {
        }
    }
}
