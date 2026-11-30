package com.antonix.vectorwristlock;

import android.os.Build;
import android.os.Message;
import android.util.Log;

import java.lang.reflect.Field;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class WristLockModule implements IXposedHookLoadPackage {
    private static final String TAG = "VectorWristLock";
    private static final String SYSTEM_UI = "com.google.android.apps.wearable.systemui";
    private static final String SUPPORTED_BUILD =
            "Mobvoi/dace/dace:13/TMDB.240925.002/379:user/release-keys";
    private static final String KEYGUARD_HANDLER =
            "com.google.android.clockwork.systemui.keyguard.KeyguardService$KeyguardHandler";
    private static final int LOCK_AFTER_WRIST_REMOVAL = 22;
    private static final int LOCK_NOW_AFTER_WRIST_REMOVAL = 23;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam app) {
        if (!SYSTEM_UI.equals(app.packageName) || !SYSTEM_UI.equals(app.processName)) {
            return;
        }
        if (!SUPPORTED_BUILD.equals(Build.FINGERPRINT)) {
            Log.w(TAG, "Unsupported firmware: " + Build.FINGERPRINT);
            return;
        }

        try {
            Class<?> handler = XposedHelpers.findClass(KEYGUARD_HANDLER, app.classLoader);
            Field service = accessibleField(handler, "this$0");
            Field controller = accessibleField(service.getType(), "mOffBodyController");
            Field detecting = accessibleField(controller.getType(), "mIsDetecting");
            XposedHelpers.findAndHookMethod(handler, "handleMessage", Message.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param)
                                throws IllegalAccessException {
                            int request = ((Message) param.args[0]).what;
                            if (request != LOCK_AFTER_WRIST_REMOVAL
                                    && request != LOCK_NOW_AFTER_WRIST_REMOVAL) {
                                return;
                            }
                            Object offBodyController = controller.get(service.get(param.thisObject));
                            // An unavailable sensor requests a lock before detection is active.
                            if (detecting.getBoolean(offBodyController)) {
                                param.setResult(null);
                                Log.i(TAG, "Suppressed wrist-removal lock");
                            }
                        }
                    });
            Log.i(TAG, "Hooked KeyguardHandler.handleMessage");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.e(TAG, "Could not install wrist lock hook", error);
        }
    }

    private static Field accessibleField(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
