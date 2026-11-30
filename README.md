# TicWatch Pro 5 modules

Vector modules for the rooted TicWatch Pro 5 (`dace`), Wear OS 4 firmware
`TMDB.240925.002`, build 379. Download the artifacts and SHA-256 checksums from
[GitHub Releases](https://github.com/AntonIXO/ticwatch-pro5-modules/releases).

| Module | Release artifact | Function |
| --- | --- | --- |
| Google Assistant / Gemini | `vector-assistant-bundle-2026-11-30.zip` | Magisk payload and companion Vector APK with Wear Assistant 1.41 compatibility hooks |
| Maps Ambient Patch 1.1.0 | `MapsAmbientPatch-debug.apk` | Enables wrist-raise wake while Google Maps is the active ambient task |
| Vector Wrist Lock 1.0.1 | `VectorWristLock-debug.apk` | Suppresses automatic locking on wrist removal after the initial unlock and preserves boot authentication |

## Google Assistant / Gemini

1. Extract the bundle. With Magisk's built-in Zygisk off, install the bundled
   NeoZygisk 2.4 and Vector 2.2 ZIPs through Magisk, then reboot.
2. Install `modules/VectorWatchSettings-debug.apk` on the watch. In Vector Manager,
   enable **Vector Watch Settings** and select `system` and
   `com.google.android.wearable.assistant` for user 0 as its scope.
3. Install `modules/google-assistant-vector-2.2.0.zip` through Magisk and reboot.
   Its installer disables the older `google-assistant-complete` overlay if present.

The November 25 source revision includes the Gemini restart-loop fix for Wear
Assistant 1.41. Availability of voice recognition and responses depends on the
installed Assistant version and Google services.

## Maps and wrist lock

Install either APK on the watch. Enable its module in Vector Manager and select
**Wear System UI** (`com.google.android.apps.wearable.systemui`, user 0) as its
scope, then reboot. The modules can be enabled independently.

[Maps Ambient Patch](maps-ambient-patch/README.md) has a settings switch and
starts enabled. [Vector Wrist Lock](vector-wrist-lock/README.md) documents how
to check wrist-removal behavior and restore the stock behavior.

## Build

Use JDK 21, Gradle 9.9.0, Android SDK Platform 35 and Build Tools 35.0.0.
Set `ANDROID_HOME` to the SDK path. Resolve the Gradle dependencies before
running the Assistant APK build, which runs offline.

```sh
./scripts/build-vector-watch-settings.sh
gradle -p maps-ambient-patch :app:assembleDebug
./vector-wrist-lock/build.sh
```

To rebuild the Assistant bundle, place the original local
`google-assistant-complete-2.2.0.zip` under `release/`. Place the ZIPs from
[Vector 2.2](https://github.com/JingMatrix/Vector/releases/tag/v2.2) and
[NeoZygisk 2.4](https://github.com/JingMatrix/NeoZygisk/releases/tag/v2.4)
under `build/vector-install/`, then run:

```sh
python3 scripts/build-vector-assistant-bundle.py
```

The APKs use Android debug signing so they can update existing installations
signed with the same key. The release bundles the original Google binaries
used by the Magisk overlay.
