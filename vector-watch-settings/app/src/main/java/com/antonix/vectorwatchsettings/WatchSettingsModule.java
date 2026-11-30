package com.antonix.vectorwatchsettings;

import android.content.ContentResolver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.app.Activity;
import android.app.Application;
import android.app.role.RoleManager;
import android.media.AudioAttributes;
import android.media.AudioTrack;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileReader;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.lang.reflect.Method;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Runtime settings and assistant routing hooks for the rooted TicWatch. */
public final class WatchSettingsModule implements IXposedHookLoadPackage {
    private static final String TAG = "VectorWatchSettings";
    private static long lastNativeDirectAsrUptime;
    // The Xposed system_server and app domains cannot read shell_data_file on
    // this TicWatch. Shared FUSE storage is readable by both; the old paths
    // remain fallbacks for devices with a different SELinux policy.
    private static final String CONFIG_PATH = "/sdcard/vector-watch-settings.properties";
    private static final String LEGACY_CONFIG_PATH = "/data/system/vector-watch-settings.properties";
    private static final String SECONDARY_CONFIG_PATH = "/data/local/tmp/vector-watch-settings.properties";
    private static final ThreadLocal<Boolean> SECURE_CONFIG_READ = new ThreadLocal<>();

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if ("com.google.android.wearable.assistant".equals(lpparam.packageName)) {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    Context context = (Context) param.args[0];
                    int version = context.getPackageManager()
                            .getPackageInfo(context.getPackageName(), 0).versionCode;
                    if (version == 311467386 && "dace".equals(Build.DEVICE) && Build.VERSION.SDK_INT == 33) {
                        hookTicWatchAssistant141(lpparam.classLoader);
                    } else if (version == 311432106 || version == 310694313) {
                        hookAssistant(lpparam.classLoader);
                    }
                }
            });
            return;
        }
        if ("com.google.android.googlequicksearchbox".equals(lpparam.packageName)) {
            hookGoogleApp(lpparam.classLoader);
            return;
        }
        if ("com.google.android.apps.bard".equals(lpparam.packageName)) {
            hookGeminiShell(lpparam.classLoader);
            return;
        }
        if ("com.google.android.tts".equals(lpparam.packageName)) {
            hookGoogleTts(lpparam.classLoader);
            return;
        }
        if (!"android".equals(lpparam.packageName)) return;
        try {
            Map<String, String> config = readConfig();
            hookSecure(lpparam.classLoader, config);
            hookGlobal(lpparam.classLoader, config);
            hookSystem(lpparam.classLoader, config);
            XposedBridge.log(TAG + ": settings hooks ready; keys=" + config.size());
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private static void hookGoogleApp(ClassLoader loader) {
        try {
            // In Google App 16.x this synthetic lambda reads the
            // com.google.android.feature.GEMINI_EXPERIENCE flag. Force only
            // the isGeminiDefaultSystemFeatureEnabled branch (case 2).
            XposedHelpers.findAndHookMethod("ajun", loader, "invoke",
                    new GeminiDefaultGateHook());
            // The forwarded entry point reaches the Google voice surface, but
            // on this Wear build it does not synthesize the same initial mic
            // click as the user-facing Voice Assist flow.  Click the actual
            // voice-search view inside the Google activity (in-process) once
            // it has been inflated; no shell input or global setting is used.
            try {
                XposedHelpers.findAndHookMethod(
                        "com.google.android.googlequicksearchbox.ImplicitGsaVoiceSearchEntrypointInternal",
                        loader, "onResume", new GeminiVoiceSurfaceHook());
                XposedBridge.log(TAG + ": Gemini entrypoint voice hook ready");
            } catch (Throwable t) {
                // This component is an Activity alias on some Google App
                // builds and has no Java class in the app ClassLoader.
                XposedBridge.log(TAG + ": Gemini entrypoint Java hook unavailable (optional)");
            }
            // The entry point immediately hands the window to GoogleAppActivity
            // on this Wear build.  The actual mic control is inflated there,
            // so hook both lifecycle points to cover delayed view inflation.
            XposedHelpers.findAndHookMethod(
                    "com.google.android.apps.search.googleapp.activity.GoogleAppActivity",
                    loader, "onResume", new GeminiVoiceSurfaceHook());
            XposedHelpers.findAndHookMethod(
                    "com.google.android.apps.search.googleapp.activity.GoogleAppActivity",
                    loader, "onWindowFocusChanged", boolean.class, new GeminiVoiceSurfaceHook());
            XposedBridge.log(TAG + ": Gemini GoogleAppActivity voice hooks ready");
            // The installed Google Search split does not declare
            // RECORD_AUDIO, but Robin/Gemini captures through this process
            // rather than the legacy voice-recognition service. Reuse the
            // shell bypass here so the delegated microphone is not rejected
            // before AudioRecord is created.
            Class<?> contextImpl = XposedHelpers.findClass("android.app.ContextImpl", loader);
            XposedHelpers.findAndHookMethod(contextImpl, "checkPermission", String.class,
                    int.class, int.class, new GeminiAudioPermissionHook());
            XposedHelpers.findAndHookMethod(contextImpl, "checkSelfPermission", String.class,
                    new GeminiAudioPermissionHook());
            XposedBridge.log(TAG + ": Google App RECORD_AUDIO hook ready");
            try {
                XposedHelpers.findAndHookMethod(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
                        loader, "onResume", new GeminiRobinSurfaceHook());
                XposedBridge.log(TAG + ": Gemini Robin voice hook ready");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin voice hook unavailable (optional)");
            }
            // Keep the response-model and the actual Robin TTS-button path
            // independent.  On recent Google App builds one optional model
            // method can disappear; previously that prevented bonn.a(Lapey)
            // from being hooked at all and silently removed the final TTS hop.
            try {
                Class<?> lanjo = XposedHelpers.findClass("Lanjo", loader);
                XposedHelpers.findAndHookMethod(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.ui.FloatyBardResponseViewModel",
                        loader, "a", lanjo, new GeminiResponseModelHook());
                XposedBridge.log(TAG + ": Gemini Robin floaty response-model hook ready");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin floaty response-model hook unavailable");
                XposedBridge.log(t);
            }
            try {
                Class<?> bonn = XposedHelpers.findClass("bonn", loader);
                if (hookSingleArgumentMethod(bonn, "a", new GeminiTtsContentHook())) {
                    XposedBridge.log(TAG + ": Gemini Robin bonn Lapey TTS hook ready");
                } else {
                    XposedBridge.log(TAG + ": Gemini Robin bonn Lapey TTS method not found");
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin bonn Lapey TTS hook unavailable");
                XposedBridge.log(t);
            }
            try {
                Class<?> bono = XposedHelpers.findClass("bono", loader);
                if (hookSingleArgumentMethod(bono, "a", new GeminiBonoTtsHook())) {
                    XposedBridge.log(TAG + ": Gemini Robin bono Lapey TTS hook ready");
                } else {
                    XposedBridge.log(TAG + ": Gemini Robin bono Lapey TTS method not found");
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin bono Lapey TTS hook unavailable");
                XposedBridge.log(t);
            }
            try {
                Class<?> lanjo = XposedHelpers.findClass("Lanjo", loader);
                XposedHelpers.findAndHookMethod(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.immersive.ImmersiveChatResponseViewModel",
                        loader, "a", new GeminiResponseModelHook());
                XposedBridge.log(TAG + ": Gemini Robin immersive response hook ready");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin immersive response hook unavailable (optional)");
            }
            try {
                Class<?> bqla = XposedHelpers.findClass("bqla", loader);
                Class<?> chatId = XposedHelpers.findClass(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.data.ChatControllerId", loader);
                Class<?> haus = XposedHelpers.findClass("haus", loader);
                XposedHelpers.findAndHookMethod(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.ui.content.response.FloatyResponsePageViewModel",
                        loader, "a", bqla, chatId, haus, new GeminiResponseModelHook());
                XposedHelpers.findAndHookMethod(
                        "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.ui.content.response.FloatyResponsePageViewModel",
                        loader, "b", XposedHelpers.findClass("brga", loader), chatId, haus,
                        new GeminiResponseModelHook());
                XposedBridge.log(TAG + ": Gemini Robin response-page TTS hook ready");
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Gemini Robin response-page TTS hook unavailable (optional)");
            }
            hookGeminiRobinTts(loader);
            hookGeminiAudioTrack(loader);
            XposedBridge.log(TAG + ": Google App Gemini-default gate ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Google App Gemini gate unavailable");
            XposedBridge.log(t);
        }
    }

    /** Resolve generated obfuscated parameter classes through the declaring
     * class.  The current Google App's Lapey is in a split class loader and
     * cannot be found by name from the base loader during package startup. */
    private static boolean hookSingleArgumentMethod(Class<?> owner, String name,
            XC_MethodHook callback) {
        for (Method method : owner.getDeclaredMethods()) {
            if (!name.equals(method.getName()) || method.getParameterTypes().length != 1) continue;
            Class<?> parameter = method.getParameterTypes()[0];
            XposedHelpers.findAndHookMethod(owner, name, parameter, callback);
            XposedBridge.log(TAG + ": hooked " + owner.getName() + "." + name
                    + "(" + parameter.getName() + ")");
            return true;
        }
        return false;
    }

    private static void hookGeminiRobinTts(ClassLoader loader) {
        try {
            // Robin renders its answer as ordinary TextViews but, on Wear
            // builds, does not invoke the Wear Assistant TTS pipeline. Watch
            // Assistant's Pixel-Watch implementation proves that the missing
            // last hop is just TextToSpeech.speak() with assistant audio use.
            // Observe only TextViews while the Robin Activity is active and
            // synthesize answer-sized natural-language strings in-process.
            XposedHelpers.findAndHookMethod(TextView.class, "setText", CharSequence.class,
                    new GeminiAnswerTextHook());
            XposedHelpers.findAndHookMethod(TextView.class, "setText", CharSequence.class,
                    TextView.BufferType.class, new GeminiAnswerTextHook());
            XposedBridge.log(TAG + ": Gemini Robin TTS bridge ready (Google TTS)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Gemini Robin TTS bridge unavailable");
            XposedBridge.log(t);
        }
    }

    /** Pixel Watch's Robin player uses an Assistant AudioTrack with unity
     * gain.  Some TicWatch AudioFlinger builds leave the ExoPlayer track at a
     * zero per-track gain after a phone-routed response.  Restore unity gain
     * immediately before playback, without changing the user's stream
     * volume or the Google Assistant routing selector. */
    private static void hookGeminiAudioTrack(ClassLoader loader) {
        try {
            XposedHelpers.findAndHookMethod(AudioTrack.class, "play", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        AudioTrack track = (AudioTrack) param.thisObject;
                        track.setVolume(1.0f);
                        XposedBridge.log(TAG + ": Gemini AudioTrack unity gain session="
                                + track.getAudioSessionId());
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": Gemini AudioTrack gain restore failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": Gemini AudioTrack playback hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Gemini AudioTrack playback hook unavailable");
            XposedBridge.log(t);
        }
    }

    private static void hookGeminiShell(ClassLoader loader) {
        try {
            // Bard shell builds omit RECORD_AUDIO from their manifest and
            // delegate capture to Google App. Allow only this package's
            // permission checks so the delegated mic path can initialize.
            Class<?> contextImpl = XposedHelpers.findClass("android.app.ContextImpl", loader);
            XposedHelpers.findAndHookMethod(contextImpl, "checkPermission", String.class,
                    int.class, int.class, new GeminiAudioPermissionHook());
            XposedHelpers.findAndHookMethod(contextImpl, "checkSelfPermission", String.class,
                    new GeminiAudioPermissionHook());
            XposedBridge.log(TAG + ": Gemini shell RECORD_AUDIO hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Gemini shell permission hook unavailable");
            XposedBridge.log(t);
        }
    }

    private static void hookGoogleTts(ClassLoader loader) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.google.android.apps.speech.tts.googletts.service.GoogleTtsService",
                    loader, "onSynthesizeText", SynthesisRequest.class,
                    SynthesisCallback.class, new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                SynthesisRequest request = (SynthesisRequest) param.args[0];
                                XposedBridge.log(TAG + ": Google TTS synth request locale="
                                        + request.getLanguage() + " text=" + request.getCharSequenceText());
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + ": Google TTS synth request unreadable");
                            }
                        }
                    });
            XposedBridge.log(TAG + ": Google TTS synthesis hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Google TTS synthesis hook unavailable");
            XposedBridge.log(t);
        }
    }

    private static void hookTicWatchAssistant141(ClassLoader loader) {
        // AssistantService uses this same capability test to select and enable
        // Edoras. Let the app reconcile both settings itself for the role holder.
        XposedHelpers.findAndHookMethod("myu", loader, "ad", Context.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!Boolean.FALSE.equals(param.getResult())) return;
                Context context = (Context) param.args[0];
                RoleManager roles = context.getSystemService(RoleManager.class);
                if (roles != null && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
                        && context.getPackageManager().hasSystemFeature("com.google.android.wearable.edoras_assistant_authentic")) {
                    param.setResult(true);
                }
            }
        });
        // This firmware's Wear SDK returns null for the optional battery saver
        // override. Use Assistant's own "no override" fallback in that case.
        XposedHelpers.findAndHookMethod("qry", loader, "t", Context.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                Throwable failure = param.getThrowable();
                if (failure instanceof NullPointerException && failure.getMessage() != null
                        && failure.getMessage().contains("BatterySaverMode.isOverridden()")) {
                    param.setResult(false);
                }
            }
        });
        XposedBridge.log(TAG + ": TicWatch Wear Assistant 1.41 compatibility ready");
    }

    private static void hookAssistant(ClassLoader loader) {
        try {
            XposedHelpers.findAndHookMethod("jup", loader, "t", Context.class,
                    new BooleanResultHook(false));
            Class<?> oya = XposedHelpers.findClass("oya", loader);
            XposedHelpers.findAndHookMethod("imt", loader, "x", oya,
                    new BooleanResultHook(true));
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": legacy AssistantWear compatibility hooks unavailable");
        }
        hookCurrentGeminiAssistant(loader);
        hookAssistantAudioTrack(loader);
        hookAssistantSodaCapture(loader);
        XposedBridge.log(TAG + ": AssistantWear/Gemini hooks ready");
    }

    /** Keep the built-in Wear Assistant surface in control for Gemini.  The
     * phone Google App/Robin surface is a separate product and must not be
     * substituted for the large-button Assistant invocation. */
    private static void hookAssistantAudioTrack(ClassLoader loader) {
        try {
            // Pixel Watch's TtsPlayer builds the final AudioTrack with
            // USAGE_ASSISTANT (16). The TicWatch feature flags take the other
            // branch and leave the track on the default usage, so the
            // phone-routed TTS stream is mixed into an inaudible category.
            // Re-apply the Pixel route only for Gemini; Google Assistant
            // keeps the stock AudioAttributes unchanged.
            XposedHelpers.findAndHookMethod(AudioTrack.Builder.class,
                    "setAudioAttributes", AudioAttributes.class, new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!isGeminiProvider() || param.args.length == 0
                            || !(param.args[0] instanceof AudioAttributes)) return;
                    AudioAttributes original = (AudioAttributes) param.args[0];
                    if (original.getContentType() != AudioAttributes.CONTENT_TYPE_SPEECH) return;
                    param.args[0] = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
                    XposedBridge.log(TAG + ": native Gemini TTS AudioTrack usage=ASSISTANT");
                }
            });
            XposedHelpers.findAndHookMethod(AudioTrack.class, "play", new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        AudioTrack track = (AudioTrack) param.thisObject;
                        track.setVolume(1.0f);
                        XposedBridge.log(TAG + ": Wear Assistant AudioTrack unity gain session="
                                + track.getAudioSessionId());
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": Wear Assistant AudioTrack gain restore failed: " + t);
                    }
                }
            });
            XposedBridge.log(TAG + ": Wear Assistant AudioTrack playback hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Wear Assistant AudioTrack playback hook unavailable");
            XposedBridge.log(t);
        }
    }

    /** The native Wear surface starts SODA with require_hotword=1 even after
     * the large Assistant button has already been pressed.  Gemini direct
     * capture is opt-in from the settings screen; Google Assistant keeps the
     * original hotword gate when the switch is off. */
    private static void hookAssistantSodaCapture(ClassLoader loader) {
        try {
            // Soda serializes its GeneratedMessageLite through obfuscated
            // wnl.i() on the current build. Hooking the serializer is reliable;
            // the private JNI native method itself is not always hookable.
            XposedHelpers.findAndHookMethod("wnl", loader, "i", new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!isGeminiProvider()) return;
                    try {
                        Object result = param.getClass().getMethod("getResult").invoke(param);
                        byte[] bytes = result instanceof byte[] ? (byte[]) result : null;
                        if (bytes != null && patchTopVarint(bytes, 3, 0)) {
                            param.setResult(bytes);
                            XposedBridge.log(TAG + ": native Gemini SODA serializer require_hotword=0");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": native Gemini SODA serializer result unavailable");
                    }
                }
            });
            XposedBridge.log(TAG + ": native Assistant SODA serializer hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": native Assistant SODA serializer hook unavailable");
            XposedBridge.log(t);
        }
        try {
            XposedHelpers.findAndHookMethod(
                    "com.google.android.libraries.assistant.soda.Soda", loader,
                    "nativeStartCapture", long.class, byte[].class,
                    new XC_MethodHook() {
                        @Override protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isGeminiProvider()) return;
                            byte[] bytes = (byte[]) param.args[1];
                            if (bytes == null) return;
                            if (patchTopVarint(bytes, 3, 0)) {
                                XposedBridge.log(TAG + ": native Gemini SODA require_hotword=0");
                            }
                        }
                    });
            XposedBridge.log(TAG + ": native Assistant SODA capture hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": native Assistant SODA capture hook unavailable");
            XposedBridge.log(t);
        }
        try {
            Class<?> xhv = XposedHelpers.findClass("xhv", loader);
            XposedHelpers.findAndHookMethod(
                    "com.google.android.libraries.assistant.soda.Soda", loader,
                    "e", xhv, new XC_MethodHook() {
                        @Override protected void afterHookedMethod(final MethodHookParam param) {
                            if (!isGeminiProvider()) return;
                            long now = SystemClock.uptimeMillis();
                            synchronized (WatchSettingsModule.class) {
                                if (now - lastNativeDirectAsrUptime < 15000L) return;
                                lastNativeDirectAsrUptime = now;
                            }
                            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                                @Override public void run() {
                                    try {
                                        // Current AssistantWear maps s(2) to
                                        // nativeStartAsr(mode=1), while s(6)
                                        // enters the speaker-enrollment path.
                                        XposedHelpers.callMethod(param.thisObject, "s", 2);
                                        XposedBridge.log(TAG + ": native Gemini SODA direct ASR started mode=1");
                                    } catch (Throwable t) {
                                        XposedBridge.log(TAG + ": native Gemini SODA direct ASR start failed");
                                    }
                                }
                            }, 350L);
                        }
                    });
            XposedBridge.log(TAG + ": native Assistant SODA direct-ASR hook ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": native Assistant SODA direct-ASR hook unavailable");
        }
    }

    private static boolean patchTopVarint(byte[] bytes, int fieldNumber, int value) {
        int i = 0;
        while (i < bytes.length) {
            int tagStart = i;
            long tag = 0; int shift = 0;
            while (i < bytes.length && shift < 32) {
                int b = bytes[i++] & 0xff;
                tag |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            if (i > bytes.length || shift >= 32) return false;
            int wire = (int) (tag & 7);
            if (wire == 0) {
                int valueStart = i; int oldLength = 0;
                while (i < bytes.length && oldLength < 5) {
                    int b = bytes[i++] & 0xff; oldLength++;
                    if ((b & 0x80) == 0) break;
                }
                if ((tag >>> 3) == fieldNumber) {
                    if (oldLength != 1 || value < 0 || value > 127) return false;
                    bytes[valueStart] = (byte) value;
                    return true;
                }
            } else if (wire == 1) {
                i += 8;
            } else if (wire == 2) {
                int length = 0; int shiftLen = 0;
                while (i < bytes.length && shiftLen < 32) {
                    int b = bytes[i++] & 0xff;
                    length |= (b & 0x7f) << shiftLen;
                    if ((b & 0x80) == 0) break;
                    shiftLen += 7;
                }
                i += length;
            } else if (wire == 5) {
                i += 4;
            } else {
                return false;
            }
            if (i < tagStart || i > bytes.length) return false;
        }
        return false;
    }

    private static boolean isGeminiProvider() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            java.lang.reflect.Method current = thread.getDeclaredMethod("currentApplication");
            current.setAccessible(true);
            Application app = (Application) current.invoke(null);
            if (app == null) return false;
            String provider = Settings.Secure.getString(
                    app.getContentResolver(), "assistant_provider");
            return "gemini".equalsIgnoreCase(provider);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void hookCurrentGeminiAssistant(ClassLoader loader) {
        try {
            // AssistantWear 1.39 moved the Pixel-Watch mode helper from
            // jup.t(Context) to pzd.v(Context). TicWatch's ModeManager
            // returns null for BatterySaverMode, so the stock call crashes
            // before SODA can enter the query state.
            XposedHelpers.findAndHookMethod("pzd", loader, "v", Context.class,
                    new BooleanResultHook(false));

            // The 1.39 hotword callback moved the final "send this trigger"
            // decision to nzi.d(...). Its return value is the acceptance bit
            // (the stock test bypass returns true); returning false here would
            // reject the trigger after native speaker-id reports false.
            Class<?> nxz = XposedHelpers.findClass("nxz", loader);
            Class<?> nzv = XposedHelpers.findClass("nzv", loader);
            XposedHelpers.findAndHookMethod("nzi", loader, "d", nxz, nzv,
                    boolean.class, new BooleanResultHook(true));
            // Native SODA 1.39 performs the first Voice Match gate before
            // nzi.d(...): SodaAudioStreamer passes wxx.e.f.b (xgx.b) to the
            // callback, and a false speaker-id bit prevents the callback from
            // ever reaching the Assistant trigger.  Mark only this hotword
            // event as verified so the existing Java bypass can run.
            Class<?> wxx = XposedHelpers.findClass("wxx", loader);
            XposedHelpers.findAndHookMethod("qxc", loader, "c", wxx,
                    new NativeSpeakerVerificationHook());
            XposedBridge.log(TAG + ": AssistantWear 1.39 compatibility hooks ready (pzd.v, nzi.d)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": AssistantWear 1.39 compatibility hooks unavailable");
            XposedBridge.log(t);
        }
        try {
            // The 1.39 native hotword path sends START_HOTWORD_QUERY back to
            // its own MainActivity even when the Gemini provider is selected.
            // Forward that handoff to Google's exported voice entry point;
            // Gemini's shell then resolves the phone-backed Gemini surface.
            XposedHelpers.findAndHookMethod("com.google.android.wearable.assistant.MainActivity", loader,
                    "onNewIntent", Intent.class, new GeminiHotwordForwardHook());
            XposedHelpers.findAndHookMethod("com.google.android.wearable.assistant.MainActivity", loader,
                    "onNewIntent", Intent.class, new GeminiInvocationRestartHook());
            XposedBridge.log(TAG + ": Gemini START_HOTWORD_QUERY forwarder ready");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": Gemini START_HOTWORD_QUERY forwarder unavailable");
            XposedBridge.log(t);
        }
        try {
            Class<?> stateClass = XposedHelpers.findClass("qwt", loader);
            // Current AssistantWear dispatches the SODA-ready callback through
            // qwu.k().  qwu.j() was the older build's name; leaving only that
            // hook lets the machine stay in HOTWORD_PROCESSING and drop the
            // direct Gemini query before recognition starts.
            XposedHelpers.findAndHookMethod("qwu", loader, "k",
                    new SleepStateSodaReadyHook(stateClass));
            XposedBridge.log(TAG + ": Gemini AssistantWear 1.39 state hooks ready (qwu.k)");
        } catch (Throwable t) {
            // Older AssistantWear releases use kbu/kcj; version-specific
            // state hooks are optional and never touch the system power policy.
            XposedBridge.log(TAG + ": Gemini state hooks unavailable on this AssistantWear build");
            XposedBridge.log(t);
        }
    }

    private static void hookSecure(ClassLoader loader, final Map<String, String> config) {
        Class<?> clazz = XposedHelpers.findClass("android.provider.Settings$Secure", loader);
        XposedHelpers.findAndHookMethod(clazz, "getStringForUser", ContentResolver.class,
                String.class, int.class, new SettingReadHook("secure", config));
        XposedHelpers.findAndHookMethod(clazz, "putStringForUser", ContentResolver.class,
                String.class, String.class, int.class, new SettingWriteHook("secure", config));
    }

    private static void hookGlobal(ClassLoader loader, final Map<String, String> config) {
        Class<?> clazz = XposedHelpers.findClass("android.provider.Settings$Global", loader);
        XposedHelpers.findAndHookMethod(clazz, "getString", ContentResolver.class,
                String.class, new SettingReadHook("global", config));
        XposedHelpers.findAndHookMethod(clazz, "putString", ContentResolver.class,
                String.class, String.class, new SettingWriteHook("global", config));
    }

    private static void hookSystem(ClassLoader loader, final Map<String, String> config) {
        Class<?> clazz = XposedHelpers.findClass("android.provider.Settings$System", loader);
        XposedHelpers.findAndHookMethod(clazz, "getStringForUser", ContentResolver.class,
                String.class, int.class, new SettingReadHook("system", config));
        XposedHelpers.findAndHookMethod(clazz, "putStringForUser", ContentResolver.class,
                String.class, String.class, int.class, new SettingWriteHook("system", config));
    }

    static Map<String, String> readConfig() {
        File file = new File(CONFIG_PATH);
        if (!file.isFile()) file = new File(LEGACY_CONFIG_PATH);
        if (!file.isFile()) file = new File(SECONDARY_CONFIG_PATH);
        if (!file.isFile()) return Collections.emptyMap();
        Map<String, String> result = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#") || !line.contains("=")) continue;
                int split = line.indexOf('=');
                String key = line.substring(0, split).trim();
                String value = line.substring(split + 1).trim();
                if (key.matches("(secure|global|system)\\.[a-zA-Z0-9_]+")
                        || key.matches("lock\\.(secure|global|system)\\.[a-zA-Z0-9_]+")
                        || key.matches("assistant\\.[a-zA-Z0-9_]+")) {
                    result.put(key, value);
                }
            }
        } catch (FileNotFoundException | SecurityException ignored) {
            return Collections.emptyMap();
        } catch (Throwable t) {
            Log.e(TAG, "Cannot read " + CONFIG_PATH, t);
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(result);
    }

    private static String dynamicOverride(String namespace, String key) {
        Map<String, String> current = readConfig();
        String provider = current.get("assistant.provider");
        if ("gemini".equalsIgnoreCase(provider)) {
            if ("assistant".equals(key)) return current.get("assistant.gemini_component");
            if ("voice_interaction_service".equals(key)) return current.get("assistant.gemini_voice_service");
        } else if ("google".equalsIgnoreCase(provider)) {
            if ("assistant".equals(key)) return current.get("assistant.google_component");
            if ("voice_interaction_service".equals(key)) return current.get("assistant.google_voice_service");
        }
        return current.get(namespace + "." + key);
    }

    private static final class SettingReadHook extends XC_MethodHook {
        private final String namespace;
        private final Map<String, String> initialConfig;
        SettingReadHook(String namespace, Map<String, String> config) { this.namespace = namespace; this.initialConfig = config; }
        @Override protected void afterHookedMethod(MethodHookParam param) {
            String key = String.valueOf(param.args[1]);
            if ("secure".equals(namespace)
                    && !Boolean.TRUE.equals(SECURE_CONFIG_READ.get())
                    && ("assistant".equals(key) || "voice_interaction_service".equals(key))) {
                ContentResolver resolver = (ContentResolver) param.args[0];
                SECURE_CONFIG_READ.set(true);
                try {
                    String provider = Settings.Secure.getString(resolver, "assistant_provider");
                    if ("gemini".equalsIgnoreCase(provider)) {
                        String setting = "assistant".equals(key)
                                ? "assistant_gemini_component" : "assistant_gemini_voice_service";
                        String value = Settings.Secure.getString(resolver, setting);
                        if (value != null && !value.isEmpty()) { param.setResult(value); return; }
                    } else if ("google".equalsIgnoreCase(provider)) {
                        String setting = "assistant".equals(key)
                                ? "assistant_google_component" : "assistant_google_voice_service";
                        String value = Settings.Secure.getString(resolver, setting);
                        if (value != null && !value.isEmpty()) { param.setResult(value); return; }
                    }
                } finally {
                    SECURE_CONFIG_READ.remove();
                }
            }
            String override = dynamicOverride(namespace, key);
            if (override == null) override = initialConfig.get(namespace + "." + key);
            if (override != null && !override.isEmpty()) param.setResult(override);
        }
    }

    private static final class SettingWriteHook extends XC_MethodHook {
        private final String namespace;
        private final Map<String, String> config;
        SettingWriteHook(String namespace, Map<String, String> config) { this.namespace = namespace; this.config = config; }
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            String key = String.valueOf(param.args[1]);
            Map<String, String> current = readConfig();
            String lock = current.get("lock." + namespace + "." + key);
            if (lock == null) lock = config.get("lock." + namespace + "." + key);
            if ("true".equalsIgnoreCase(lock)) param.setResult(Boolean.TRUE);
        }
    }

    private static final class GeminiAudioPermissionHook extends XC_MethodHook {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            Object permission = param.args[0];
            if ("android.permission.RECORD_AUDIO".equals(permission)) param.setResult(0);
        }
    }

    private static final class GeminiHotwordForwardHook extends XC_MethodHook {
        private static long lastForwardUptime;

        @Override protected void beforeHookedMethod(MethodHookParam param) {
            Context context = (Context) param.thisObject;
            String provider = Settings.Secure.getString(context.getContentResolver(), "assistant_provider");
            if (!"gemini".equalsIgnoreCase(provider)) {
                Map<String, String> config = readConfig();
                if (!"gemini".equalsIgnoreCase(config.get("assistant.provider"))) return;
            }
            Intent original = (Intent) param.args[0];
            if (original == null || !"android.intent.action.START_HOTWORD_QUERY".equals(original.getAction())) return;
            // The user-facing Gemini invocation is the built-in Wear Assistant
            // MainActivity.  Do not replace it with Google App/Robin: that
            // was only a diagnostic fallback and is a different surface.
            XposedBridge.log(TAG + ": retained native Wear Assistant START_HOTWORD_QUERY for Gemini");
        }
    }

    /** Reused MainActivity instances can receive VOICE_ASSIST via onNewIntent
     * after the previous SODA session has already stopped. In that state the
     * UI resumes but no new SODA session is created. Recreate the activity for
     * a fresh Assistant lifecycle; debounce the callback so a single request
     * cannot loop. */
    private static final class GeminiInvocationRestartHook extends XC_MethodHook {
        private static long lastRestartUptime;

        @Override protected void afterHookedMethod(final MethodHookParam param) {
            if (!isGeminiProvider() || !(param.thisObject instanceof Activity)) return;
            Intent intent = (Intent) param.args[0];
            if (intent == null || !"android.intent.action.VOICE_ASSIST".equals(intent.getAction())) return;
            long now = SystemClock.uptimeMillis();
            synchronized (GeminiInvocationRestartHook.class) {
                if (now - lastRestartUptime < 5000L) return;
                lastRestartUptime = now;
            }
            final Activity activity = (Activity) param.thisObject;
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            activity.recreate();
                            XposedBridge.log(TAG + ": recreated reused Gemini MainActivity for VOICE_ASSIST");
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + ": Gemini MainActivity recreate failed: " + t);
                    }
                }
            }, 80L);
        }
    }

    private static final class GeminiRobinSurfaceHook extends XC_MethodHook {
        private static long lastTapUptime;
        private static volatile Activity activeActivity;
        @Override protected void afterHookedMethod(final MethodHookParam param) {
            if (!(param.thisObject instanceof Activity)) return;
            final Activity activity = (Activity) param.thisObject;
            activeActivity = activity;
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    if (activity.isFinishing()) return;
                    long now = SystemClock.uptimeMillis();
                    synchronized (GeminiRobinSurfaceHook.class) {
                        if (now - lastTapUptime < 15000L) return;
                        lastTapUptime = now;
                    }
                    MotionEvent down = MotionEvent.obtain(now, now,
                            MotionEvent.ACTION_DOWN, 272f, 360f, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 40,
                            MotionEvent.ACTION_UP, 272f, 360f, 0);
                    try {
                        activity.dispatchTouchEvent(down);
                        activity.dispatchTouchEvent(up);
                        XposedBridge.log(TAG + ": dispatched Gemini Robin mic tap in-process");
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                }
            }, 6000);
        }
    }

    private static final class GeminiAnswerTextHook extends XC_MethodHook {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Activity activity = GeminiRobinSurfaceHook.activeActivity;
            if (activity == null || activity.isFinishing()) return;
            Object value = param.args.length == 0 ? null : param.args[0];
            if (!(value instanceof CharSequence)) return;
            GeminiRobinTts.speakCandidate(activity, value.toString());
        }
    }

    private static final class GeminiResponseModelHook extends XC_MethodHook {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Activity activity = GeminiRobinSurfaceHook.activeActivity;
            if (activity == null || activity.isFinishing() || param.args.length == 0) return;
            GeminiRobinTts.speakObject(activity, param.thisObject);
            GeminiRobinTts.speakObject(activity, param.args[0]);
        }
    }

    private static final class GeminiTtsContentHook extends XC_MethodHook {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Activity activity = GeminiRobinSurfaceHook.activeActivity;
            if (activity == null || activity.isFinishing() || param.args.length == 0) return;
            try {
                Object response = param.args[0];
                Object ttsContent = XposedHelpers.getObjectField(response, "g");
                Object text = ttsContent == null ? null : XposedHelpers.getObjectField(ttsContent, "a");
                if (text instanceof String) {
                    if (startRobinNativeTts(param.thisObject, ttsContent, (String) text)) {
                        XposedBridge.log(TAG + ": Robin native TtsContent playback started");
                    } else {
                        GeminiRobinTts.speakTrustedCandidate(activity, (String) text);
                        XposedBridge.log(TAG + ": Robin Lapey TtsContent captured by fallback");
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Robin Lapey TtsContent unavailable: " + t);
            }
        }

        private static boolean startRobinNativeTts(Object controller, Object ttsContent, String text) {
            try {
                Object speechController = XposedHelpers.getObjectField(controller, "d");
                if (speechController == null) return false;
                ClassLoader loader = controller.getClass().getClassLoader();
                Class<?> lavwb = XposedHelpers.findClass("Lavwb", loader);
                Object utterance = lavwb.getConstructor(String.class, String.class)
                        .newInstance(text, null);
                Object mode = XposedHelpers.getStaticObjectField(
                        XposedHelpers.findClass("Lavyo", loader), "d");
                Object config = XposedHelpers.getStaticObjectField(
                        XposedHelpers.findClass(
                                "com.google.android.apps.search.assistant.surfaces.voice.robin.speech.AudioSessionConfig",
                                loader), "a");
                XposedHelpers.callMethod(speechController, "q", ttsContent, utterance, mode, config);
                return true;
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Robin native TTS start failed: " + t);
                return false;
            }
        }
    }

    /** bono is the helper used by the current Robin build to decide whether
     * the TTS button is visible.  It sees the same final Lapey object even
     * when bonn is constructed by a different generated component. */
    private static final class GeminiBonoTtsHook extends XC_MethodHook {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Activity activity = GeminiRobinSurfaceHook.activeActivity;
            if (activity == null || activity.isFinishing() || param.args.length == 0) return;
            Object response = param.args[0];
            try {
                Object ttsContent = XposedHelpers.getObjectField(response, "g");
                Object text = ttsContent == null ? null : XposedHelpers.getObjectField(ttsContent, "a");
                if (text instanceof String) {
                    GeminiRobinTts.speakTrustedCandidate(activity, (String) text);
                    XposedBridge.log(TAG + ": Robin bono TtsContent captured");
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": Robin bono TtsContent unavailable: " + t);
            }
        }
    }

    /** Pixel-Watch-compatible local TTS fallback for Gemini Robin answers. */
    private static final class GeminiRobinTts {
        private static final Object LOCK = new Object();
        private static TextToSpeech engine;
        private static boolean ready;
        private static String pending;
        private static String lastText;
        private static long lastSpeakUptime;

        static void speakCandidate(final Activity activity, String raw) {
            final String text = normalize(raw);
            if (!isAnswerCandidate(text)) return;
            enqueue(activity, text);
        }

        static void speakTrustedCandidate(final Activity activity, String raw) {
            final String text = normalize(raw);
            if (text.isEmpty() || text.length() > 4000 || isIgnoredResponse(text)) return;
            enqueue(activity, text);
        }

        private static void enqueue(final Activity activity, final String text) {
            synchronized (LOCK) {
                long now = SystemClock.uptimeMillis();
                if (text.equals(lastText) && now - lastSpeakUptime < 60000L) return;
                pending = text;
                if (engine != null && ready) {
                    speakLocked(text, now);
                    return;
                }
                if (engine != null) return;
                final Application app = activity.getApplication();
                try {
                    // This is the engine shipped in the Pixel-Watch payload.
                    engine = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                        @Override public void onInit(int status) {
                            synchronized (LOCK) {
                                if (status != TextToSpeech.SUCCESS || engine == null) {
                                    XposedBridge.log(TAG + ": Gemini TTS init failed status=" + status);
                                    engine = null;
                                    return;
                                }
                                try {
                                    engine.setAudioAttributes(new AudioAttributes.Builder()
                                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                            .build());
                                    engine.setLanguage(Locale.getDefault());
                                    ready = true;
                                    if (pending != null) speakLocked(pending, SystemClock.uptimeMillis());
                                } catch (Throwable t) {
                                    XposedBridge.log(TAG + ": Gemini TTS setup failed");
                                    XposedBridge.log(t);
                                }
                            }
                        }
                    }, "com.google.android.tts");
                } catch (Throwable t) {
                    XposedBridge.log(TAG + ": Google TTS engine unavailable");
                    XposedBridge.log(t);
                    engine = null;
                }
            }
        }

        static void speakObject(Activity activity, Object root) {
            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            String ttsContent = findLapeyTts(root, 0, seen);
            if (ttsContent != null) {
                speakTrustedCandidate(activity, ttsContent);
                return;
            }
            seen.clear();
            String trusted = findLapjpString(root, 0, seen);
            if (trusted != null) {
                speakTrustedCandidate(activity, trusted);
                return;
            }
            seen.clear();
            String candidate = findNaturalString(root, 0, seen);
            if (candidate != null) speakCandidate(activity, candidate);
        }

        private static String findLapeyTts(Object value, int depth, Set<Object> seen) {
            if (value == null || depth > 7 || seen.contains(value)) return null;
            Class<?> type = value.getClass();
            if (type.isPrimitive() || type.isEnum() || type.getName().startsWith("java.")
                    || type.getName().startsWith("android.") || type.getName().startsWith("kotlin.")) return null;
            if ("Lapey".equals(type.getName())) {
                try {
                    Object tts = XposedHelpers.getObjectField(value, "g");
                    Object text = tts == null ? null : XposedHelpers.getObjectField(tts, "a");
                    if (text instanceof String && !normalize((String) text).isEmpty()) return (String) text;
                } catch (Throwable ignored) {}
            }
            seen.add(value);
            for (java.lang.reflect.Field field : allFields(type)) {
                try {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    String found = findLapeyTts(field.get(value), depth + 1, seen);
                    if (found != null) return found;
                } catch (Throwable ignored) {}
            }
            return null;
        }

        private static String findLapjpString(Object value, int depth, Set<Object> seen) {
            if (value == null || depth > 7 || seen.contains(value)) return null;
            Class<?> type = value.getClass();
            if (type.isPrimitive() || type.isEnum() || type.getName().startsWith("java.")
                    || type.getName().startsWith("android.") || type.getName().startsWith("kotlin.")) return null;
            if (isLapjp(type)) {
                try {
                    Object text = type.getMethod("b").invoke(value);
                    if (text instanceof String && !normalize((String) text).isEmpty()) return (String) text;
                } catch (Throwable ignored) {}
            }
            seen.add(value);
            for (java.lang.reflect.Field field : allFields(type)) {
                try {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    String found = findLapjpString(field.get(value), depth + 1, seen);
                    if (found != null) return found;
                } catch (Throwable ignored) {}
            }
            return null;
        }

        private static String findNaturalString(Object value, int depth, Set<Object> seen) {
            if (value == null || depth > 6 || seen.contains(value)) return null;
            if (value instanceof CharSequence) {
                String text = normalize(value.toString());
                return isAnswerCandidate(text) ? text : null;
            }
            Class<?> type = value.getClass();
            if (type.isPrimitive() || type.isEnum() || type.getName().startsWith("java.")
                    || type.getName().startsWith("android.") || type.getName().startsWith("kotlin.")) return null;
            // Robin's answer model is Lapjp. Its stable public b() contract
            // returns the rendered answer text even when the UI is Compose and
            // no TextView is created.
            if (isLapjp(type)) {
                try {
                    java.lang.reflect.Method textMethod = type.getMethod("b");
                    Object text = textMethod.invoke(value);
                    if (text instanceof String) {
                        String candidate = normalize((String) text);
                        if (isAnswerCandidate(candidate)) return candidate;
                    }
                } catch (Throwable ignored) {}
            }
            seen.add(value);
            String best = null;
            for (java.lang.reflect.Field field : allFields(type)) {
                try {
                    if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                    field.setAccessible(true);
                    String found = findNaturalString(field.get(value), depth + 1, seen);
                    if (found != null && (best == null || found.length() > best.length())) best = found;
                } catch (Throwable ignored) {}
            }
            return best;
        }

        private static boolean isLapjp(Class<?> type) {
            for (Class<?> current = type; current != null; current = current.getSuperclass()) {
                if ("Lapjp".equals(current.getName())) return true;
            }
            return false;
        }

        private static java.util.List<java.lang.reflect.Field> allFields(Class<?> type) {
            java.util.ArrayList<java.lang.reflect.Field> fields = new java.util.ArrayList<>();
            for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
                Collections.addAll(fields, current.getDeclaredFields());
            }
            return fields;
        }

        private static void speakLocked(String text, long now) {
            if (engine == null || !ready) return;
            Bundle params = new Bundle();
            params.putString(TextToSpeech.Engine.KEY_PARAM_STREAM,
                    Integer.toString(android.media.AudioManager.STREAM_MUSIC));
            String utterance = "gemini-" + now;
            int result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utterance);
            lastText = text;
            lastSpeakUptime = now;
            pending = null;
            XposedBridge.log(TAG + ": Gemini TTS speak result=" + result + " text=" + text);
        }

        private static String normalize(String raw) {
            if (raw == null) return "";
            return raw.replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
        }

        private static boolean isAnswerCandidate(String text) {
            if (text.length() < 10 || text.length() > 1200) return false;
            if (text.indexOf(' ') < 0 || text.indexOf('\n') == 0) return false;
            if (isIgnoredResponse(text)) return false;
            String lower = text.toLowerCase(Locale.ROOT);
            if (text.matches("[A-Z0-9 _:/.-]+")) return false;
            // Robin first renders questions/transcripts; answer cards are
            // declarative text and normally contain punctuation or a digit.
            return text.indexOf('?') < 0 || text.length() > 80;
        }

        private static boolean isIgnoredResponse(String text) {
            String lower = text.toLowerCase(Locale.ROOT);
            String[] ignored = {"gemini is your new", "speak now", "listening", "to resume",
                    "tap anywhere", "voice search", "try asking", "what time is it",
                    "what time is", "what time", "what is the time",
                    "gemini is replacing google assistant", "hi anton", "what's on your mind"};
            for (String marker : ignored) if (lower.contains(marker)) return true;
            return false;
        }
    }

    private static final class GeminiDefaultGateHook extends XC_MethodHook {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            Object cid = XposedHelpers.getIntField(param.thisObject, "$cid");
            if (cid instanceof Integer && ((Integer) cid) == 2) param.setResult(Boolean.TRUE);
        }
    }

    private static final class GeminiVoiceSurfaceHook extends XC_MethodHook {
        private static long lastSyntheticTapUptime;
        private boolean clicked;

        @Override protected void afterHookedMethod(final MethodHookParam param) {
            if (clicked || !(param.thisObject instanceof Activity)) return;
            final Activity activity = (Activity) param.thisObject;
            final Handler handler = new Handler(Looper.getMainLooper());
            for (int delay = 1000; delay <= 12000; delay += 1000) {
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (clicked) return;
                        View root = activity.getWindow().getDecorView();
                        View target = findVoiceSearchTarget(activity, root);
                        if (target != null && target.isShown() && target.isEnabled()) {
                            clicked = target.performClick();
                            if (clicked) {
                                XposedBridge.log(TAG + ": clicked Google voice-search surface in-process");
                            }
                        }
                    }
                }, delay);
            }
            // Google App's Wear voice plate often ends its first automatic
            // session with "To resume, tap anywhere".  There is no clickable
            // mic child in that WebView state, so reproduce the same local
            // touch through the Activity window instead of shell input.
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (clicked || activity.isFinishing()) return;
                    long now = SystemClock.uptimeMillis();
                    synchronized (GeminiVoiceSurfaceHook.class) {
                        if (now - lastSyntheticTapUptime < 15000L) return;
                        lastSyntheticTapUptime = now;
                    }
                    MotionEvent down = MotionEvent.obtain(now, now,
                            MotionEvent.ACTION_DOWN, 233f, 233f, 0);
                    MotionEvent up = MotionEvent.obtain(now, now + 40,
                            MotionEvent.ACTION_UP, 233f, 233f, 0);
                    try {
                        activity.dispatchTouchEvent(down);
                        activity.dispatchTouchEvent(up);
                        clicked = true;
                        XposedBridge.log(TAG + ": dispatched Gemini voice-resume tap in-process");
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                }
            }, 20000);
        }

        private static View findVoiceSearchTarget(Activity activity, View root) {
            if (root == null) return null;
            String[] ids = {"googleapp_voice_search_mic_icon", "googleapp_mic_icon"};
            for (String name : ids) {
                int id = activity.getResources().getIdentifier(
                        name, "id", activity.getPackageName());
                if (id != 0) {
                    View candidate = root.findViewById(id);
                    if (candidate != null && candidate.isClickable()) return candidate;
                }
            }
            return findVoiceSearchTargetRecursive(root);
        }

        private static View findVoiceSearchTargetRecursive(View view) {
            CharSequence description = view.getContentDescription();
            if (view.isClickable() && description != null
                    && "Voice search".contentEquals(description)) return view;
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View found = findVoiceSearchTargetRecursive(group.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }
    }

    private static final class NativeSpeakerVerificationHook extends XC_MethodHook {
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object event = param.args[0];
                Object hotwordInfo = XposedHelpers.getObjectField(event, "e");
                Object speakerInfo = hotwordInfo == null
                        ? null : XposedHelpers.getObjectField(hotwordInfo, "f");
                if (speakerInfo != null) {
                    java.lang.reflect.Field verified = speakerInfo.getClass().getField("b");
                    verified.setBoolean(speakerInfo, true);
                    XposedBridge.log(TAG + ": forced native SODA speaker-id event verified");
                }
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": native SODA speaker-id event shape unavailable");
                XposedBridge.log(t);
            }
        }
    }

    private static final class SleepStateSodaReadyHook extends XC_MethodHook {
        private final Class<?> stateClass;
        SleepStateSodaReadyHook(Class<?> stateClass) { this.stateClass = stateClass; }
        @Override protected void beforeHookedMethod(MethodHookParam param) {
            if (!isGeminiProvider()) return;
            try {
                Object machine = XposedHelpers.getObjectField(param.thisObject, "b");
                Object streaming = XposedHelpers.getStaticObjectField(stateClass, "f");
                XposedHelpers.callMethod(machine, "q", streaming);
                XposedBridge.log(TAG + ": native Gemini SODA ready -> STREAMING");
                param.setResult(null);
            } catch (Throwable t) {
                XposedBridge.log(TAG + ": native Gemini SODA ready state transition failed");
                XposedBridge.log(t);
            }
        }
    }

    private static final class BooleanResultHook extends XC_MethodHook {
        private final boolean value;
        BooleanResultHook(boolean value) { this.value = value; }
        @Override protected void beforeHookedMethod(MethodHookParam param) { param.setResult(value); }
    }
}
