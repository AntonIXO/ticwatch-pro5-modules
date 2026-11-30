#!/usr/bin/env bash
set -Eeuo pipefail
root_dir="$(cd "$(dirname "$0")/.." && pwd)"
sdk_dir="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
export ANDROID_HOME="$sdk_dir"
test -f "$sdk_dir/platforms/android-35/android.jar"
mkdir -p "$root_dir/build/vector-watch-settings/stubs" "$root_dir/vector-watch-settings/libs"
mapfile -t sources < <(find "$root_dir/vector-watch-settings/stubs/src" -name '*.java' | sort)
javac -cp "$sdk_dir/platforms/android-35/android.jar" \
  -d "$root_dir/build/vector-watch-settings/stubs" "${sources[@]}"
jar cf "$root_dir/vector-watch-settings/libs/vector-legacy-stubs.jar" \
  -C "$root_dir/build/vector-watch-settings/stubs" .
gradle --offline --no-daemon -p "$root_dir/vector-watch-settings" :app:assembleDebug
cp "$root_dir/vector-watch-settings/app/build/outputs/apk/debug/app-debug.apk" \
  "$root_dir/build/vector-watch-settings/VectorWatchSettings-debug.apk"
