package net.minecraftforge.fml.util;

public class ObfuscationReflectionHelper {
    public static class UnableToFindMethodException extends RuntimeException {
        public UnableToFindMethodException(String message) {
            super(message);
        }
    }

    public static class UnableToFindFieldException extends RuntimeException {
        public UnableToFindFieldException(String message) {
            super(message);
        }
    }

    public static java.lang.reflect.Method findMethod(Class<?> clazz, String name,
                                                      Class<?>... parameterTypes) {
        try {
            return clazz.getDeclaredMethod(name, parameterTypes);
        } catch (NoSuchMethodException e) {
            throw new UnableToFindMethodException(name);
        }
    }

    public static Object getPrivateValue(Class<?> clazz, Object instance, String name) {
        try {
            java.lang.reflect.Field f = clazz.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(instance);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    public static void setPrivateValue(Class<?> clazz, Object instance, String name, Object value) {
        try {
            java.lang.reflect.Field f = clazz.getDeclaredField(name);
            f.setAccessible(true);
            f.set(instance, value);
        } catch (ReflectiveOperationException ignored) {
        }
    }
}
