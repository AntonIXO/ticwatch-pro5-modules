# Maps Ambient Patch

Vector/Xposed module for TicWatch Pro 5 on Wear OS build 379. Raising your wrist
wakes the display while Google Maps is the active Clockwork ambient task,
including while the screen is off and Maps is queued to resume. On other tasks,
the tilt listener follows the stock watch settings.

## Build and install

Use JDK 21, Gradle 9.8.2 and Android SDK Platform 35. Point `ANDROID_HOME` to
the SDK or set `sdk.dir` in `local.properties`.

```sh
gradle :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Enable **Maps Ambient Patch** in Vector, select
`com.google.android.apps.wearable.systemui` as its scope, and restart the Wear
SystemUI process to load the hooks. The APK uses package
`com.antonix.mapsambientpatch`.

The feature is on by default once the module is loaded. The **Maps Ambient
Patch** app can turn it off and on with root access. An explicit choice persists
across restarts. You can also set the value directly via ADB while SystemUI is
running.

```sh
adb shell settings put secure maps.ambient_bright_on_wrist 1
```
