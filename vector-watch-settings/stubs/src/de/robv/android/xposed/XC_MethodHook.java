package de.robv.android.xposed;

public class XC_MethodHook {
    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
    protected void afterHookedMethod(MethodHookParam param) throws Throwable {}

    public static class MethodHookParam {
        public Object[] args;
        public Object thisObject;
        public Object getResult() { return null; }
        public Throwable getThrowable() { return null; }
        public void setResult(Object result) {}
    }

    public class Unhook {}
}
