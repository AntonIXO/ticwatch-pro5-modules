#!/usr/bin/env bash
# Select the installed Vector route persistently, without restarting Assistant.
set -Eeuo pipefail
watch="${WATCH_SERIAL:-$(adb get-serialno)}"
adb -s "$watch" get-state >/dev/null
adb -s "$watch" shell su -c sh <<'REMOTE'
set -eu
cli=/data/adb/modules/zygisk_vector/cli
test -f /data/adb/modules/google-assistant-vector/module.prop
test ! -f /data/adb/modules/google-assistant-vector/disable
test ! -f /data/adb/modules/zygisk_vector/disable
pm path com.antonix.vectorwatchsettings >/dev/null
"$cli" status
"$cli" modules enable com.antonix.vectorwatchsettings
"$cli" scope set com.antonix.vectorwatchsettings system/0 com.google.android.wearable.assistant/0
if [ -d /data/adb/modules/google-assistant-complete ]; then
  touch /data/adb/modules/google-assistant-complete/disable
fi
settings put secure assistant com.google.android.wearable.assistant/.MainActivity
settings put secure voice_interaction_service com.google.android.wearable.assistant/com.google.android.libraries.search.assistant.invocation.android.voiceinteraction.service.assemblies.edoras.EdorasVoiceInteractionService
settings put secure voice_recognition_service com.google.android.googlequicksearchbox/com.google.android.voicesearch.serviceapi.GoogleRecognitionService
"$cli" scope ls com.antonix.vectorwatchsettings
settings get secure assistant
settings get secure voice_interaction_service
REMOTE
