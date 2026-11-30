package de.robv.android.xposed;

public final class XposedHelpers {
    private XposedHelpers() {}
    public static Class<?> findClass(String name, ClassLoader loader) { return null; }
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String method, Object... args) { return null; }
    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader loader, String method, Object... args) { return null; }
    public static Object getObjectField(Object object, String field) { return null; }
    public static Object getStaticObjectField(Class<?> clazz, String field) { return null; }
    public static Object callMethod(Object object, String method, Object... args) { return null; }
    public static int getIntField(Object object, String field) { return 0; }
}
