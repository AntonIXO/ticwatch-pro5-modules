# Vector Wrist Lock

Xposed module for TicWatch Pro 5 (`dace`), Wear OS 4 firmware `TMDB.240925.002`
build `379`. It suppresses auto-lock when the watch is taken off after
unlocking. Display timeouts, boot authentication and explicit lock
requests use separate paths.

In this firmware, Wear System UI listens to the wake-up variant of Android's
type 34 sensor. `KeyguardOffBodyController` forwards removal events to
`KeyguardService`. The hook intercepts that service's off-body messages
22 and 23 in `KeyguardHandler.handleMessage(Message)` during active detection.
This also skips the immediate sleep bundled with message 23.
The controller can still request a fallback lock if the sensor is absent,
and the controller and other sensor listeners still receive real readings.
The module checks the firmware fingerprint before installing the hook.

## Build

Run `./build.sh` from the repository root with a JDK, `zip`, Android SDK platform
35 and build tools 35.0.0 installed. The signed APK is written to
`build/VectorWristLock-debug.apk`. Vector provides the Xposed classes at runtime.

## Enable or disable

Install the APK on the watch. In Vector Manager, enable **Vector Wrist Lock**
with **Wear System UI** (`com.google.android.apps.wearable.systemui`, user 0)
as its only scope. Reboot the watch.

With ADB connected to the watch, monitor the hook with
`adb logcat -s VectorWristLock:I`. After the initial unlock, put on the watch
until it detects contact, take it off, and wake the screen. The expected log
entry is `Suppressed wrist-removal lock`.

To restore the firmware behavior, disable **Vector Wrist Lock** in Vector
Manager and reboot.

## Device check

On firmware 379 with Vector 2.2, version 1.0.1 loaded in Wear System UI after
a process restart. Two physical off-body transitions produced
`Suppressed wrist-removal lock`. With the watch still off the wrist, waking
the screen left `deviceLocked=0` and kept the keyguard hidden.
