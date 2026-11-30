package com.antonix.mapsambientpatch;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import static com.antonix.mapsambientpatch.MapsAmbientSettingsActivity.DEFAULT_ENABLED;
import static com.antonix.mapsambientpatch.MapsAmbientSettingsActivity.ENABLED_KEY;

public final class MapsAmbientModule implements IXposedHookLoadPackage {
    private static final String TAG = "MapsAmbientPatch";
    private static final String SYSTEM_UI = "com.google.android.apps.wearable.systemui";
    private static final String AMBIENT = "com.google.android.clockwork.systemui.ambient.";
    private static final String MAPS = "com.google.android.apps.maps";
    private static final String BEDTIME = "bedtime_mode";
    private static final String THEATER = "theater_mode_on";

    private volatile boolean mapsTiltEnabled;
    private Handler handler;
    private Object tiltListener;
    private ContentResolver resolver;
    private ContentObserver observer;
    private String taskPackage;

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam load) {
        if (!SYSTEM_UI.equals(load.packageName) || !SYSTEM_UI.equals(load.processName)) {
            return;
        }

        try {
            ClassLoader loader = load.classLoader;
            Class<?> service = XposedHelpers.findClass(AMBIENT + "AmbientService", loader);
            Class<?> taskState = XposedHelpers.findClass(AMBIENT + "AmbientTaskStateMachine", loader);
            Class<?> config = XposedHelpers.findClass(AMBIENT + "DefaultAmbientConfigProvider", loader);
            Class<?> dream = XposedHelpers.findClass(AMBIENT + "DreamScreenOnController", loader);
            handler = new Handler(Looper.getMainLooper());

            XposedHelpers.findAndHookMethod(config, "isTiltToWakeEnabled", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (mapsTiltEnabled) param.setResult(true);
                }
            });

            XposedHelpers.findAndHookMethod(dream, "enterDreamScreenOnState", String.class,
                    new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    // Let TiltSensorListener take its stock full-display wake path for this gaze.
                    if (mapsTiltEnabled && "gaze".equals(param.args[0])) param.setResult(false);
                }
            });

            XposedHelpers.findAndHookMethod(taskState, "updateTargetTaskLocked", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    String target = ambientTaskPackage(param.thisObject);
                    // The state machine still holds its lock. Rearm the sensor on the main thread.
                    handler.post(() -> updateTask(target));
                }
            });

            XposedHelpers.findAndHookMethod(service, "onDestroy", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    disconnect();
                }
            });
            XposedHelpers.findAndHookMethod(service, "onCreate", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    connect((Context) param.thisObject);
                }
            });
            Log.i(TAG, "Installed Clockwork ambient task and wrist-gesture hooks");
        } catch (Throwable error) {
            Log.e(TAG, "Clockwork ambient hooks unavailable", error);
        }
    }

    private static String ambientTaskPackage(Object stateMachine) {
        Object task = XposedHelpers.getObjectField(stateMachine, "mTargetTask");
        if (task == null) return null;
        ComponentName top = (ComponentName) XposedHelpers.getObjectField(task, "topActivity");
        return top == null ? null : top.getPackageName();
    }

    private void connect(Context service) {
        tiltListener = XposedHelpers.getObjectField(service, "mTiltSensorListener");
        resolver = service.getContentResolver();
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) {
                updateTilt();
            }
        };
        resolver.registerContentObserver(Settings.Secure.getUriFor(ENABLED_KEY), false, observer);
        resolver.registerContentObserver(Settings.Global.getUriFor(BEDTIME), false, observer);
        resolver.registerContentObserver(Settings.Global.getUriFor(THEATER), false, observer);
        Object stateMachine = XposedHelpers.getObjectField(service, "mTaskStateMachine");
        updateTask(ambientTaskPackage(stateMachine));
    }

    private void disconnect() {
        if (observer != null) resolver.unregisterContentObserver(observer);
        observer = null;
        resolver = null;
        tiltListener = null;
        taskPackage = null;
        mapsTiltEnabled = false;
    }

    private void updateTask(String target) {
        taskPackage = target;
        updateTilt();
    }

    private void updateTilt() {
        if (tiltListener == null) return;

        boolean active = MAPS.equals(taskPackage)
                && Settings.Secure.getInt(resolver, ENABLED_KEY, DEFAULT_ENABLED) == 1
                && Settings.Global.getInt(resolver, BEDTIME, 0) == 0
                && Settings.Global.getInt(resolver, THEATER, 0) == 0;
        if (active == mapsTiltEnabled) return;

        mapsTiltEnabled = active;
        try {
            // The config getter alone does not update the cached flag or wake-up sensor.
            XposedHelpers.callMethod(tiltListener, "onTiltToWakeEnabledChanged", active);
            Sensor sensor = (Sensor) XposedHelpers.getObjectField(tiltListener, "mCurrentSensor");
            Log.i(TAG, "Maps wrist wake " + (active ? "enabled" : "released")
                    + ", ambient task=" + taskPackage
                    + ", wake-up sensor=" + (sensor != null && sensor.isWakeUpSensor()));
        } catch (Throwable error) {
            mapsTiltEnabled = false;
            Log.e(TAG, "Could not reconfigure the wrist-tilt listener", error);
        }
    }
}
