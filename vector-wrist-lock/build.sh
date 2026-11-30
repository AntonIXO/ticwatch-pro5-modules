#!/usr/bin/env bash
set -Eeuo pipefail

root="$(cd "$(dirname "$0")" && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
tools="$sdk/build-tools/${ANDROID_BUILD_TOOLS_VERSION:-35.0.0}"
android_jar="$sdk/platforms/android-35/android.jar"
output="$root/build"
work="$(mktemp -d)"
trap 'rm -rf -- "$work"' EXIT

mkdir -p "$output" "$work/stubs" "$work/classes" "$work/dex"
mapfile -t stubs < <(find "$root/stubs/src" -name '*.java' | sort)
javac --release 8 -cp "$android_jar" -d "$work/stubs" "${stubs[@]}"
javac --release 8 -cp "$android_jar:$work/stubs" -d "$work/classes" \
    "$root/src/com/antonix/vectorwristlock/WristLockModule.java"
jar cf "$work/stubs.jar" -C "$work/stubs" .
jar cf "$work/module.jar" -C "$work/classes" .
"$tools/d8" --min-api 33 --lib "$android_jar" --classpath "$work/stubs.jar" \
    --output "$work/dex" "$work/module.jar"
"$tools/aapt2" link -I "$android_jar" --manifest "$root/AndroidManifest.xml" \
    --version-code 2 --version-name 1.0.1 -A "$root/assets" -o "$work/unsigned.apk"
(cd "$work/dex" && zip -q -0 "$work/unsigned.apk" classes.dex)
"$tools/zipalign" -f 4 "$work/unsigned.apk" "$work/aligned.apk"

keystore="${ANDROID_DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
if [[ ! -f "$keystore" ]]; then
    mkdir -p "$(dirname "$keystore")"
    keytool -genkeypair -keystore "$keystore" -storepass android -keypass android \
        -alias androiddebugkey -dname 'CN=Android Debug,O=Android,C=US' \
        -keyalg RSA -keysize 2048 -validity 10000
fi
"$tools/apksigner" sign --ks "$keystore" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out "$work/VectorWristLock-debug.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/VectorWristLock-debug.apk"
mv "$work/VectorWristLock-debug.apk" "$output/"
printf '%s\n' "$output/VectorWristLock-debug.apk"
